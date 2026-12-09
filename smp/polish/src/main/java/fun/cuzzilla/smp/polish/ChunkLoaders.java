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
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.persistence.PersistentDataType;

/**
 * Chunk loaders (owner, 2026-12-09): an expensive craftable lodestone that keeps its own chunk loaded while nobody is
 * near (furnaces, hoppers, redstone, animals keep going). Recipe: obsidian corners, an eye of ender on top, three diamond
 * blocks and a netherite ingot in the middle. {@code per-player} each, {@code max-total} on the server (weak CPU).
 * Only the tagged item loads chunks: a plain lodestone stays vanilla. Season worlds only (qol.worlds), so the museum and
 * the arena never register the recipe. A plugin chunk ticket per loader, saved in loaders.yml and restored on start.
 * The block can't be blown up, pushed or burned; breaking it gives the loader back.
 */
final class ChunkLoaders implements Listener {
    private final SmpPolish plugin;
    private final File file;
    private final NamespacedKey tag, recipeKey;
    private final Map<String, Loader> loaders = new LinkedHashMap<>();
    private boolean broken;

    ChunkLoaders(SmpPolish plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "loaders.yml");
        this.tag = new NamespacedKey(plugin, "chunk-loader");
        this.recipeKey = new NamespacedKey(plugin, "chunk_loader");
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
        Bukkit.getWorlds().forEach(this::ticketsFor);
        Bukkit.getScheduler().runTaskTimer(plugin, this::verify, 1200, 1200);
        plugin.testHooks().state("loaders", a -> {
            List<Map<String, Object>> l = new ArrayList<>();
            for (Loader x : loaders.values()) {
                World w = Bukkit.getWorld(x.world());
                l.add(Map.of("owner", x.ownerName(), "world", x.world(), "x", x.x(), "y", x.y(), "z", x.z(),
                        "ticket", w != null && w.getPluginChunkTickets().getOrDefault(plugin, List.of()).stream()
                                .anyMatch(c -> c.getX() == x.chunkX() && c.getZ() == x.chunkZ()),
                        "loaded", w != null && w.isChunkLoaded(x.chunkX(), x.chunkZ())));
            }
            return Map.of("loaders", l, "recipe", Bukkit.getRecipe(recipeKey) != null);
        });
        plugin.testHooks().state("loader-item", a -> {            // gives the tagged item: `state loader-item <player>`
            Player p = Bukkit.getPlayerExact(a);
            if (p != null) p.getInventory().addItem(item());
            return Map.of("given", p != null);
        });
        plugin.testHooks().reset("loaders", () -> {
            for (Loader x : List.copyOf(loaders.values())) release(x);
            loaders.clear();
            save();
        });
    }

    private boolean on() {
        return plugin.settings().on("chunk-loaders.enabled") && !plugin.settings().qolWorlds().isEmpty();
    }

    private int perPlayer() { return plugin.settings().merged().getInt("chunk-loaders.per-player"); }
    private int maxTotal() { return plugin.settings().merged().getInt("chunk-loaders.max-total"); }

    ItemStack item() {
        ItemStack s = new ItemStack(Material.LODESTONE);
        s.editMeta(m -> {
            m.displayName(Component.text("Chunk Loader", Brand.GLOW).decoration(TextDecoration.ITALIC, false));
            m.lore(List.of(
                    Component.text("keeps its chunk loaded while you're away", Brand.IRON).decoration(TextDecoration.ITALIC, false),
                    Component.text(perPlayer() + " per player · break it to take it back", Brand.IRON).decoration(TextDecoration.ITALIC, false)));
            m.setEnchantmentGlintOverride(true);
            m.getPersistentDataContainer().set(tag, PersistentDataType.BYTE, (byte) 1);
        });
        return s;
    }

    boolean isLoaderItem(ItemStack s) {
        return s != null && s.getType() == Material.LODESTONE && s.hasItemMeta()
                && s.getItemMeta().getPersistentDataContainer().has(tag, PersistentDataType.BYTE);
    }

    private Loader at(Block b) {
        return loaders.get(b.getWorld().getName() + ":" + b.getX() + ":" + b.getY() + ":" + b.getZ());
    }

    // ------------------------------------------------------------------ discovery
    @EventHandler
    void onJoin(PlayerJoinEvent e) {
        if (on()) e.getPlayer().discoverRecipe(recipeKey);          // shows in the recipe book: the discovery path
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onCraft(CraftItemEvent e) {
        if (isLoaderItem(e.getRecipe().getResult()) && e.getWhoClicked() instanceof Player p)
            plugin.hints().offer(p, "chunk-loader", Placeholder.unparsed("n", Integer.toString(perPlayer())));
    }

    // ------------------------------------------------------------------ place / break
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onPlace(BlockPlaceEvent e) {
        if (!isLoaderItem(e.getItemInHand())) return;
        Player p = e.getPlayer();
        Block b = e.getBlockPlaced();
        if (!on() || !plugin.settings().qol(b.getWorld())) {
            e.setCancelled(true);
            plugin.messenger().send(p, "chunk-loader-world", Messenger.Channel.ACTIONBAR);
            return;
        }
        LoaderRules.Verdict v = LoaderRules.place(loaders.values(), p.getUniqueId(), b.getWorld().getName(), b.getX(), b.getZ(),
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
        b.getWorld().addPluginChunkTicket(l.chunkX(), l.chunkZ(), plugin);
        save();
        long mine = LoaderRules.owned(loaders.values(), p.getUniqueId());
        plugin.messenger().send(p, "chunk-loader-placed", Messenger.Channel.CHAT,
                Placeholder.unparsed("cx", Integer.toString(l.chunkX())), Placeholder.unparsed("cz", Integer.toString(l.chunkZ())),
                Placeholder.unparsed("used", Long.toString(mine)), Placeholder.unparsed("n", Integer.toString(perPlayer())));
        plugin.hints().offer(p, "chunk-loader", Placeholder.unparsed("n", Integer.toString(perPlayer())));
        plugin.testHooks().log("SMPLOADER", Map.of("event", "placed", "player", p.getName(), "x", l.x(), "y", l.y(), "z", l.z()));
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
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
    private boolean guarded(Block b) { return at(b) != null; }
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

    // ------------------------------------------------------------------ tickets
    @EventHandler
    void onWorldLoad(WorldLoadEvent e) {
        ticketsFor(e.getWorld());
    }

    private void ticketsFor(World w) {
        if (!on()) return;
        for (Loader l : loaders.values()) if (l.world().equals(w.getName())) w.addPluginChunkTicket(l.chunkX(), l.chunkZ(), plugin);
    }

    private void release(Loader l) {
        World w = Bukkit.getWorld(l.world());
        if (w != null) w.removePluginChunkTicket(l.chunkX(), l.chunkZ(), plugin);
    }

    /** A loader whose block is gone some other way (/setblock, /fill) stops loading its chunk. Once a minute. */
    private void verify() {
        boolean changed = false;
        for (Loader l : List.copyOf(loaders.values())) {
            World w = Bukkit.getWorld(l.world());
            if (w == null || !w.isChunkLoaded(l.chunkX(), l.chunkZ())) continue;
            if (w.getBlockAt(l.x(), l.y(), l.z()).getType() != Material.LODESTONE) {
                loaders.remove(l.key());
                release(l);
                changed = true;
                plugin.getLogger().info("chunk loader of " + l.ownerName() + " at " + l.key() + " is gone: released");
            }
        }
        if (changed) save();
    }

    // ------------------------------------------------------------------ admin (/smppolish loaders)
    List<Loader> list() {
        return List.copyOf(loaders.values());
    }

    boolean remove(String key) {
        Loader l = loaders.remove(key);
        if (l == null) return false;
        release(l);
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
        ConfigurationSection s = loaded.yaml().getConfigurationSection("loaders");
        if (s != null) for (String k : s.getKeys(false)) {
            try {
                ConfigurationSection c = s.getConfigurationSection(k);
                Loader l = new Loader(UUID.fromString(c.getString("owner")), c.getString("owner-name", ""), c.getString("world"),
                        c.getInt("x"), c.getInt("y"), c.getInt("z"), c.getLong("placed"));
                loaders.put(l.key(), l);
            } catch (RuntimeException ex) {
                plugin.getLogger().log(Level.SEVERE, "unreadable chunk loader " + k + " (dropped)", ex);
            }
        }
    }

    private void save() {
        if (broken) return;
        YamlConfiguration y = new YamlConfiguration();
        int i = 0;
        for (Loader l : loaders.values()) {
            String p = "loaders.l" + i++;
            y.set(p + ".owner", l.owner().toString());
            y.set(p + ".owner-name", l.ownerName());
            y.set(p + ".world", l.world());
            y.set(p + ".x", l.x()); y.set(p + ".y", l.y()); y.set(p + ".z", l.z());
            y.set(p + ".placed", l.placed());
        }
        try {
            SafeYaml.save(y, file);
        } catch (IOException ex) {
            plugin.getLogger().log(Level.SEVERE, "could not save " + file, ex);
        }
    }
}
