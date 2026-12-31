package fun.cuzzilla.smp.polish;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.tree.LiteralCommandNode;
import fun.cuzzilla.smp.polish.core.KitSpec;
import fun.cuzzilla.smp.polish.core.SpawnLine;
import fun.cuzzilla.smp.polish.core.Streaks;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.GameMode;
import org.bukkit.GameRules;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerCommandSendEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerPickupArrowEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.scoreboard.DisplaySlot;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Scoreboard;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

import static com.mojang.brigadier.Command.SINGLE_SUCCESS;

/**
 * KitPvP arena (owner, 2026-12-05; docs/KITPVP-PLAN.md): a custom map on its OWN small server (compose service
 * "kitpvp"), reached from Server Links / the site's /kitpvp/ page, never inside the SMP.
 * <p>
 * Active only with {@code kitpvp.server: true} (kitpvp/polish.yml). The map is never written: auto-save off, chunks
 * dropped unsaved (the world was converted once by ./ops.sh kitpvp-install, which also set every generator to void, so
 * nothing new can generate), adventure mode, a world border around the arena box. Everyone starts in the spawn safe
 * zone with a compass that opens the kit menu; a kit is needed to walk out, it stays until death, and walking back
 * in with one is refused (no hiding: /spawn takes you back and resets the kit). Kills, deaths, streaks and bounties
 * live in core/Streaks and are saved to plugins/SmpPolish/kitpvp-stats.json (the stats page reads them).
 */
final class KitPvp implements Listener {
    static final String ARENA_FILE = "kitpvp-arena.txt", STATS_FILE = "kitpvp-stats.json", SPOT_FILE = "kitpvp-spot.yml";

    record Kit(String id, String name, Material icon, String about, List<KitSpec.Item> armor, List<KitSpec.Item> items,
               List<KitSpec.Effect> effects) {
    }

    /** The kit menu's own holder, so its clicks are recognised (and always cancelled). */
    static final class Menu implements InventoryHolder {
        Inventory inv;
        UUID duel;                           // asking this player for a duel; null = the kit for the arena
        final List<String> slots = new ArrayList<>();

        @Override public Inventory getInventory() {
            return inv;
        }
    }

    private final SmpPolish plugin;
    private final NamespacedKey menuKey;
    private final Map<String, Kit> kits = new LinkedHashMap<>();
    private final Map<UUID, String> kitOf = new ConcurrentHashMap<>();
    private final Map<UUID, BukkitTask> spawnTimers = new HashMap<>();
    private final Map<UUID, Location> spawnFrom = new HashMap<>();     // where /spawn was typed (a nudge doesn't cancel)
    private final Map<UUID, Long> lastNag = new HashMap<>();
    private final Map<Integer, List<KitSpec.Item>> rewardItems = new HashMap<>();
    private final Map<Integer, List<KitSpec.Effect>> rewardEffects = new HashMap<>();
    private final Gson gson = new GsonBuilder().setPrettyPrinting().create();
    private Streaks streaks;
    private int[] box;                       // arena x1 z1 x2 z2 (kitpvp-arena.txt), null = not installed
    private Location spot;                   // spawn (kitpvp-spot.yml, else config, else the world spawn)
    private double radius;
    private int[] zone;                      // safe zone box x1 z1 x2 z2 (kitpvp-spot.yml "zone"), null = the circle
    private final Map<java.util.UUID, int[]> zoneCorner = new HashMap<>();   // /kitpvp zone pos1, waiting for pos2
    private boolean dirty;
    private SpawnLine line;                  // the one line between spawn and arena, made from the spot, the zone and the platform
    private double lineFloor;                                               // lower than this (feet) nobody is on the spawn's platform
    private final Map<UUID, Long> clickedPlayer = new HashMap<>();           // one click must not do two things: it also uses the item in the hand
    private final KitDuels duels;

    KitPvp(SmpPolish plugin) {
        this.plugin = plugin;
        this.menuKey = new NamespacedKey(plugin, "kit-menu");
        this.duels = new KitDuels(plugin, this);
        if (!active()) return;
        Bukkit.getPluginManager().registerEvents(duels, plugin);
        ConfigurationSection s = section("kitpvp.streaks");
        streaks = new Streaks(s.getIntegerList("announce"), s.getInt("every"), s.getInt("bounty-start"),
                cfg().getLong("combat-tag-seconds") * 1000L)
                .repeatWindow(s.getLong("repeat-kill-minutes", 0) * 60_000L);
        loadKits();
        loadStats();
        box = readBox();
        Bukkit.getScheduler().runTask(plugin, () -> {
            for (World w : Bukkit.getWorlds()) setUp(w);
            spot = readSpot();
            radius = readRadius();
            zone = readZone();
            drawLine();
            duels.build(spot);
            plugin.getLogger().info("kitpvp: arena " + (box == null ? "NOT INSTALLED (./ops.sh kitpvp-install)" : java.util.Arrays.toString(box))
                    + ", spawn " + fmt(spot) + (zone == null ? " r=" + radius : " zone " + java.util.Arrays.toString(zone))
                    + ", " + kits.size() + " kits");
            for (Player p : Bukkit.getOnlinePlayers()) reset(p, true);
        });
        Bukkit.getScheduler().runTaskTimer(plugin, this::saveIfDirty, 20 * 30, 20 * 30);
        plugin.testHooks().state("kitpvp", a -> {
            Map<String, Object> players = new LinkedHashMap<>();
            for (Player p : Bukkit.getOnlinePlayers()) {
                Streaks.Record r = streaks.get(p.getUniqueId());
                players.put(p.getName(), Map.of("kit", kitOf.getOrDefault(p.getUniqueId(), ""), "kills", r.kills,
                        "deaths", r.deaths, "streak", r.streak, "best", r.best, "bounties", r.bounties,
                        "wanted", streaks.wanted(p.getUniqueId()), "glowing", p.isGlowing(), "safe", inZone(p.getLocation()),
                        "tagged", streaks.tagged(p.getUniqueId(), plugin.clock().millis())));
            }
            World w = Bukkit.getWorlds().get(0);
            Map<String, Object> out = new LinkedHashMap<>(Map.of("installed", box != null, "spawn", fmt(spot), "radius", radius,
                    "kits", List.copyOf(kits.keySet()), "border", w.getWorldBorder().getSize(), "autosave", w.isAutoSave(), "players", players));
            out.put("line", line == null ? "" : line.isPlatform() ? "blocks " + line.blocks() : "circle");
            out.put("zone", zone == null ? null : List.of(zone[0], zone[1], zone[2], zone[3]));
            return out;
        });
    }

    boolean active() {
        return plugin.settings().on("kitpvp.server");
    }

    private ConfigurationSection cfg() {
        return plugin.settings().merged().getConfigurationSection("kitpvp");
    }

    /**
     * A whole section (kits, rewards): the private file's own if it has one, else the public default. Bukkit's
     * getConfigurationSection on a path only the defaults have returns a NEW EMPTY section, not the default's keys.
     */
    private ConfigurationSection section(String path) {
        var m = plugin.settings().merged();
        ConfigurationSection s = m.getConfigurationSection(path);
        if ((s == null || s.getKeys(false).isEmpty()) && m.getDefaults() != null) s = m.getDefaults().getConfigurationSection(path);
        return s;
    }

    private static String fmt(Location l) {
        return l == null ? "?" : String.format(Locale.ROOT, "%.1f %.1f %.1f", l.getX(), l.getY(), l.getZ());
    }

    // ------------------------------------------------------------------ setup
    private void loadKits() {
        ConfigurationSection ks = section("kitpvp.kits");
        if (ks == null) return;
        for (String id : ks.getKeys(false)) {
            ConfigurationSection k = ks.getConfigurationSection(id);
            try {
                Material icon = Material.matchMaterial(k.getString("icon", "iron_sword"));
                kits.put(id, new Kit(id, k.getString("name", id), icon == null ? Material.IRON_SWORD : icon, k.getString("about", ""),
                        KitSpec.items(k.getStringList("armor")), KitSpec.items(k.getStringList("items")),
                        KitSpec.effects(k.getStringList("effects"))));
            } catch (IllegalArgumentException e) {
                plugin.getLogger().warning("kitpvp: kit " + id + " skipped: " + e.getMessage());
            }
        }
        ConfigurationSection rw = section("kitpvp.streaks.rewards");
        if (rw != null) for (String n : rw.getKeys(false)) {
            try {
                rewardItems.put(Integer.parseInt(n), KitSpec.items(rw.getStringList(n + ".items")));
                rewardEffects.put(Integer.parseInt(n), KitSpec.effects(rw.getStringList(n + ".effects")));
            } catch (IllegalArgumentException e) {
                plugin.getLogger().warning("kitpvp: streak reward " + n + " skipped: " + e.getMessage());
            }
        }
    }

    private int[] readBox() {
        File f = new File(plugin.getDataFolder(), ARENA_FILE);
        try {
            String[] p = Files.readString(f.toPath()).trim().split("\\s+");
            return new int[]{Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3])};
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private Location readSpot() {
        World w = Bukkit.getWorlds().get(0);
        YamlConfiguration own = YamlConfiguration.loadConfiguration(new File(plugin.getDataFolder(), SPOT_FILE));
        String s = own.getString("spawn", cfg().getString("spawn"));
        if (s != null && !s.isBlank()) {
            String[] p = s.trim().split("\\s+");
            try {
                return new Location(w, Double.parseDouble(p[0]), Double.parseDouble(p[1]), Double.parseDouble(p[2]),
                        p.length > 3 ? Float.parseFloat(p[3]) : 0f, 0f);
            } catch (RuntimeException e) {
                plugin.getLogger().warning("kitpvp: bad spawn '" + s + "', using the world spawn");
            }
        }
        return w.getSpawnLocation().add(0.5, 0, 0.5);
    }

    /** The safe-zone box ("x1 z1 x2 z2") from kitpvp-spot.yml, or null (then the circle around the spawn applies). */
    private int[] readZone() {
        YamlConfiguration own = YamlConfiguration.loadConfiguration(new File(plugin.getDataFolder(), SPOT_FILE));
        String s = own.getString("zone", "");
        if (s == null || s.isBlank()) return null;
        try {
            String[] p = s.trim().split("\\s+");
            return new int[]{Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3])};
        } catch (RuntimeException e) {
            plugin.getLogger().warning("kitpvp: bad zone '" + s + "', using the circle");
            return null;
        }
    }

    private double readRadius() {
        YamlConfiguration own = YamlConfiguration.loadConfiguration(new File(plugin.getDataFolder(), SPOT_FILE));
        return own.getDouble("safe-radius", cfg().getDouble("safe-radius"));
    }

    private void setUp(World w) {
        w.setAutoSave(false);
        w.setGameRule(GameRules.ADVANCE_TIME, false);
        w.setGameRule(GameRules.ADVANCE_WEATHER, false);
        w.setGameRule(GameRules.SPAWN_MOBS, false);
        w.setGameRule(GameRules.MOB_GRIEFING, false);
        w.setGameRule(GameRules.RANDOM_TICK_SPEED, 0);
        w.setGameRule(GameRules.FIRE_SPREAD_RADIUS_AROUND_PLAYER, 0);
        w.setGameRule(GameRules.IMMEDIATE_RESPAWN, true);
        w.setGameRule(GameRules.KEEP_INVENTORY, false);
        w.setGameRule(GameRules.RESPAWN_RADIUS, 0);
        w.setGameRule(GameRules.SHOW_ADVANCEMENT_MESSAGES, false);   // "Suit Up" on every kit pick is noise
        for (Chunk c : w.getLoadedChunks()) clearMobs(c);
        if (w.getEnvironment() == World.Environment.NORMAL) {
            w.setTime(cfg().getLong("time"));
            w.setStorm(false);
            w.setThundering(false);
            if (box != null) {
                double m = cfg().getDouble("border-margin");
                w.getWorldBorder().setCenter((box[0] + box[2] + 1) / 2.0, (box[1] + box[3] + 1) / 2.0);
                w.getWorldBorder().setSize(Math.max(box[2] - box[0] + 1, box[3] - box[1] + 1) + 2 * m);
                w.getWorldBorder().setWarningDistance(0);
            }
        }
    }

    // ------------------------------------------------------------------ never written back (like Season 0)
    @EventHandler(priority = EventPriority.MONITOR)
    void onUnload(ChunkUnloadEvent e) {
        if (active()) e.setSaveChunk(false);
    }

    /**
     * Mobs saved in the old map (a 2016 slime wanders the arena) would fight the players, and items left lying around
     * (raw chicken, feathers) are clutter nobody can pick up: only decoration (frames, stands, paintings) stays.
     */
    @EventHandler
    void onChunkLoad(ChunkLoadEvent e) {
        if (active()) clearMobs(e.getChunk());
    }

    private void clearMobs(Chunk c) {
        for (Entity en : c.getEntities())
            if (en instanceof org.bukkit.entity.Mob || en instanceof org.bukkit.entity.Item || en instanceof org.bukkit.entity.ExperienceOrb)
                en.remove();
    }

    void shutdown() {
        if (!active()) return;
        duels.shutdown();
        saveStats();
        for (World w : Bukkit.getWorlds())
            for (Chunk c : w.getLoadedChunks()) c.unload(false);
    }

    // ------------------------------------------------------------------ stats file
    private void loadStats() {
        File f = new File(plugin.getDataFolder(), STATS_FILE);
        if (!f.isFile()) return;
        try {
            Type t = new TypeToken<Map<String, Streaks.Record>>() { }.getType();
            Map<String, Streaks.Record> m = gson.fromJson(Files.readString(f.toPath(), StandardCharsets.UTF_8), t);
            if (m != null) m.forEach((id, r) -> {
                r.streak = 0;                                    // a restart ends every streak
                if (r.kits == null) r.kits = new HashMap<>();
                streaks.all().put(UUID.fromString(id), r);
            });
        } catch (IOException | RuntimeException e) {
            plugin.getLogger().log(Level.WARNING, "kitpvp: could not read " + STATS_FILE + " (kept aside)", e);
            f.renameTo(new File(f.getPath() + ".bad-" + System.currentTimeMillis()));
        }
    }

    private void saveIfDirty() {
        if (dirty) saveStats();
    }

    private void saveStats() {
        if (streaks == null) return;
        dirty = false;
        Map<String, Streaks.Record> m = new LinkedHashMap<>();
        streaks.all().forEach((id, r) -> m.put(id.toString(), r));
        File f = new File(plugin.getDataFolder(), STATS_FILE), tmp = new File(plugin.getDataFolder(), STATS_FILE + ".tmp");
        try {
            plugin.getDataFolder().mkdirs();
            Files.writeString(tmp.toPath(), gson.toJson(m), StandardCharsets.UTF_8);
            Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            plugin.getLogger().log(Level.WARNING, "kitpvp: could not save " + STATS_FILE, e);
        }
    }

    /** Everyone's numbers for the stats page (StatsExport). */
    Map<UUID, Streaks.Record> records() {
        return streaks == null ? Map.of() : streaks.all();
    }

    // ------------------------------------------------------------------ spawn + safe zone
    private boolean exempt(Player p) {
        return p.hasPermission("smppolish.admin") && p.getGameMode() == GameMode.CREATIVE;    // an op building/checking
    }

    boolean inZone(Location l) {
        if (spot == null || !l.getWorld().equals(spot.getWorld())) return false;
        if (duels.inHall(l)) return false;                   // straight below the spawn, but not a part of it
        if (line != null) return l.getY() >= lineFloor && line.inside(l.getX(), l.getZ());
        if (zone != null) return KitSpec.inBox(l.getX(), l.getZ(), zone[0], zone[1], zone[2], zone[3]);
        return KitSpec.inZone(l.getX(), l.getZ(), spot.getX(), spot.getZ(), radius);
    }

    /**
     * Where the spawn ends (core/SpawnLine): an op's box, else the platform the spawn point stands on, else the circle. The circle
     * alone left the platform's corners and most of its rim in the arena (owner, 12-23: stuck there). Off
     * ({@code kitpvp.spawn-edge: false}) = the old rules.
     */
    private void drawLine() {
        line = null;
        lineFloor = Double.NEGATIVE_INFINITY;
        if (spot == null || !cfg().getBoolean("spawn-edge")) return;
        if (zone != null) {
            line = SpawnLine.box(zone[0], zone[1], zone[2], zone[3]);
            return;
        }
        World w = spot.getWorld();
        int y = (int) Math.ceil(spot.getY()) - 1;
        line = SpawnLine.platform((x, z) -> {
            org.bukkit.block.Block b = w.getBlockAt(x, y, z);
            if (b.isPassable()) return false;
            return b.getCollisionShape().getBoundingBoxes().stream().anyMatch(a -> a.getMaxY() > 0.99);
        }, spot.getBlockX(), spot.getBlockZ(), (int) radius + 8);
        if (line != null) lineFloor = y + 0.5;                   // pressed against the platform's side, down on the ground, is the arena
        else line = SpawnLine.circle(spot.getX(), spot.getZ(), radius);
    }

    Location spawn() {
        return spot != null ? spot.clone() : Bukkit.getWorlds().get(0).getSpawnLocation().add(0.5, 0, 0.5);
    }

    /** Back to spawn with no kit: cleared, healed, the compass in the first slot. */
    private void reset(Player p, boolean teleport) {
        kitOf.remove(p.getUniqueId());
        cancelSpawnTimer(p);
        if (!exempt(p) && p.getGameMode() != GameMode.ADVENTURE) p.setGameMode(GameMode.ADVENTURE);
        p.getInventory().clear();
        p.setItemOnCursor(null);
        for (PotionEffect e : p.getActivePotionEffects()) p.removePotionEffect(e.getType());
        var max = p.getAttribute(Attribute.MAX_HEALTH);
        p.setHealth(max == null ? 20 : max.getValue());
        p.setFoodLevel(20);
        p.setSaturation(0f);
        p.setFireTicks(0);
        p.setFallDistance(0);
        p.setGlowing(streaks.wanted(p.getUniqueId()));
        p.getInventory().setItem(0, menuItem());
        p.getInventory().setHeldItemSlot(0);
        if (teleport) p.teleport(spawn());
        duels.offerWatch(p);
        sidebar(p);
        if (duels.on() && Bukkit.getOnlinePlayers().stream().anyMatch(o -> !o.equals(p) && inZone(o.getLocation())))
            plugin.hints().offer(p, "kitpvp-duel");
    }

    private ItemStack menuItem() {
        Material m = Material.matchMaterial(java.util.Objects.toString(cfg().getString("menu-item"), "compass"));
        ItemStack it = new ItemStack(m == null ? Material.COMPASS : m);
        ItemMeta meta = it.getItemMeta();
        meta.displayName(Component.text("kits", Brand.GLOW).decoration(TextDecoration.ITALIC, false)
                .append(Component.text(" · right-click", Brand.IRON)));
        meta.getPersistentDataContainer().set(menuKey, PersistentDataType.BYTE, (byte) 1);
        it.setItemMeta(meta);
        return it;
    }

    private boolean isMenuItem(ItemStack it) {
        return it != null && it.hasItemMeta() && it.getItemMeta().getPersistentDataContainer().has(menuKey, PersistentDataType.BYTE);
    }

    private void nag(Player p, String key, TagResolver... values) {
        long now = plugin.clock().millis();
        Long last = lastNag.get(p.getUniqueId());
        if (last != null && now - last < 1500) return;
        lastNag.put(p.getUniqueId(), now);
        plugin.messenger().send(p, key, Messenger.Channel.ACTIONBAR, values);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onJoin(PlayerJoinEvent e) {
        if (!active()) return;
        Player p = e.getPlayer();
        streaks.seen(p.getUniqueId(), p.getName());
        if (box == null && !p.hasPermission("smppolish.admin")) {
            p.kick(Component.text("the kitpvp arena isn't set up yet", Brand.IRON));
            return;
        }
        reset(p, true);                                          // always spawn: never left outside the border
        p.showTitle(Title.title(Component.text("KITPVP", Brand.GLOW), Component.text("pick a kit · walk out · fight", Brand.IRON),
                Title.Times.times(Duration.ofMillis(300), Duration.ofSeconds(2), Duration.ofMillis(800))));
        // the credit is in both: the map's licence asks for it (kitpvp/README.md)
        plugin.messenger().send(p, plugin.hints().firstTime(p, "kitpvp-welcome") ? "kitpvp-welcome" : "kitpvp-welcome-short", Messenger.Channel.CHAT, Placeholder.unparsed("credit", java.util.Objects.toString(cfg().getString("credit"), "")));
    }

    /** Logging out mid-fight is a death, and the last hitter gets the kill. */
    @EventHandler(priority = EventPriority.MONITOR)
    void onQuit(PlayerQuitEvent e) {
        if (!active()) return;
        Player p = e.getPlayer();
        cancelSpawnTimer(p);
        clickedPlayer.remove(p.getUniqueId());
        if (duels.quit(p)) {                                     // a duel is given up, never a death in the arena
            kitOf.remove(p.getUniqueId());
            lastNag.remove(p.getUniqueId());
            return;
        }
        if (kitOf.remove(p.getUniqueId()) != null && streaks.tagged(p.getUniqueId(), plugin.clock().millis())) {
            Bukkit.getOnlinePlayers().forEach(o -> { if (!o.equals(p)) plugin.messenger().send(o, "kitpvp-combat-log",
                    Messenger.Channel.CHAT, Placeholder.unparsed("player", p.getName())); });
            died(p, null, true);
        }
        lastNag.remove(p.getUniqueId());
    }

    @EventHandler(ignoreCancelled = true)
    void onMove(PlayerMoveEvent e) {
        // position, not block: the zone's edge runs through the middle of blocks
        if (!active() || !e.hasChangedPosition() || exempt(e.getPlayer())) return;
        Player p = e.getPlayer();
        if (duels.holds(p)) {
            duels.moved(e, p);
            return;
        }
        double ceiling = cfg().getDouble("ceiling-y");
        if (ceiling > 0 && e.getTo().getY() > ceiling && e.getTo().getY() > e.getFrom().getY()) {
            Location back = e.getFrom().clone();
            back.setY(Math.min(back.getY(), ceiling));
            e.setTo(back);                                       // keep looking around, just not any higher
            p.setVelocity(p.getVelocity().setY(Math.min(0, p.getVelocity().getY())));
            nag(p, "kitpvp-ceiling");
            return;
        }
        boolean was = inZone(e.getFrom()), now = inZone(e.getTo());
        if (was && !now && !kitOf.containsKey(p.getUniqueId())) {
            stop(e, true);
            nag(p, "kitpvp-need-kit");
        } else if (!was && (now || atEdge(e.getTo())) && kitOf.containsKey(p.getUniqueId())) {
            stop(e, false);
            if (now) nag(p, "kitpvp-no-hiding");
        }
        Location from = spawnFrom.get(p.getUniqueId());
        if (from != null && (!from.getWorld().equals(e.getTo().getWorld()) || from.distanceSquared(e.getTo()) > 1.5 * 1.5)) {
            cancelSpawnTimer(p);
            nag(p, "kitpvp-spawn-cancel");
        }
    }

    /** Blocks a tick: steering against it in the air takes more than a second to come back. */
    private static final double PUSH = 0.35;

    /** Outside, but so close that a step nobody is told of would lead in ({@link SpawnLine#GAP}). */
    private boolean atEdge(Location l) {
        return line != null && l.getWorld().equals(spot.getWorld()) && l.getY() >= lineFloor && line.near(l.getX(), l.getZ()) && !duels.inHall(l);
    }

    /**
     * The line stops them like a wall does: along it and down they go on. Cancelling the step put them back at the old height too,
     * so whoever fell beside the platform while holding towards it hung in the air.
     */
    private void stop(PlayerMoveEvent e, boolean in) {
        if (line == null) {
            e.setCancelled(true);
            return;
        }
        Player p = e.getPlayer();
        Location from = e.getFrom(), to = e.getTo().clone();
        double[] xz = line.slide(in, from.getX(), from.getZ(), to.getX(), to.getZ());
        to.setX(xz[0]);
        to.setZ(xz[1]);
        double dy = to.getY() - from.getY();
        // Beside the platform there is nothing to stand on. With a delay their game has landed them on it before our answer is there, and from its
        // height it steps up again at once, for as long as they hold towards it: so down they go, further than a step reaches.
        if (!in && dy <= 0 && lineFloor > Double.NEGATIVE_INFINITY && to.getY() <= lineFloor + 0.6) {
            Location low = to.clone();
            low.setY(Math.min(to.getY(), lineFloor - 0.2));
            if (fits(p, low)) {
                to = low;
                dy = Math.min(dy, -0.2);
            }
        }
        // Every answer of ours holds their fall until their game has heard it. Steering on, they needed one after the other, hung in the air and were
        // thrown out for flying (12-31: from 200 ms on; the old rules at any delay). One push away from the platform, and they are past it before they are back.
        double pushX = 0, pushZ = 0;
        if (!in && dy < 0) {
            double[] away = line.off(to.getX(), to.getZ(), SpawnLine.GAP + 0.2);
            double ax = away[0] - to.getX(), az = away[1] - to.getZ(), len = Math.hypot(ax, az);
            if (len > 0) {
                pushX = ax / len * PUSH;
                pushZ = az / len * PUSH;
                Location out = to.clone();
                out.setX(away[0]);
                out.setZ(away[1]);
                if (fits(p, out)) to = out;                      // (room for the step they take before the push arrives)
            }
        }
        if (!fits(p, to)) {                                      // beside the step they took there may be a block
            to.setX(from.getX());
            to.setZ(from.getZ());
            if (!fits(p, to)) {
                to.setY(from.getY());
                dy = 0;
            }
        }
        e.setTo(to);
        if (dy < -0.1 || pushX != 0 || pushZ != 0) {             // being put somewhere stops a fall: it goes on
            org.bukkit.util.Vector on = new org.bukkit.util.Vector(pushX, Math.min(dy, -0.1), pushZ);
            Bukkit.getScheduler().runTask(plugin, () -> { if (p.isOnline()) p.setVelocity(on); });
        }
    }

    private static boolean fits(Player p, Location at) {
        var b = org.bukkit.util.BoundingBox.of(at.toVector().add(new org.bukkit.util.Vector(0, p.getHeight() / 2, 0)),
                p.getWidth() / 2 - 0.001, p.getHeight() / 2 - 0.001, p.getWidth() / 2 - 0.001);
        return !p.getWorld().hasCollisionsIn(b);
    }

    /** Pearls and chorus fruit follow the same zone rules as walking (a pearl into the safe zone mid-fight = immunity). */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    void onTeleport(org.bukkit.event.player.PlayerTeleportEvent e) {
        if (!active() || exempt(e.getPlayer()) || e.getTo() == null) return;
        var cause = e.getCause();
        if (cause != org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.ENDER_PEARL
                && cause != org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.CONSUMABLE_EFFECT) return;
        Player p = e.getPlayer();
        if (duels.holds(p)) {
            if (!duels.mayTeleport(p, e.getTo())) e.setCancelled(true);
            return;
        }
        if (!inZone(e.getFrom()) && inZone(e.getTo()) && kitOf.containsKey(p.getUniqueId())) {
            e.setCancelled(true);
            nag(p, "kitpvp-no-hiding");
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    void onRespawn(PlayerRespawnEvent e) {
        if (!active()) return;
        Player p = e.getPlayer();
        Location pit = duels.respawnAt(p);
        if (pit != null) {
            e.setRespawnLocation(pit);
            return;
        }
        e.setRespawnLocation(spawn());
        Bukkit.getScheduler().runTask(plugin, () -> { if (p.isOnline()) reset(p, false); });
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onPortal(PlayerPortalEvent e) {
        if (active() && !exempt(e.getPlayer())) e.setCancelled(true);
    }

    // ------------------------------------------------------------------ kit menu
    @EventHandler(priority = EventPriority.HIGH)
    void onUse(PlayerInteractEvent e) {
        if (!active() || e.getHand() != EquipmentSlot.HAND) return;
        boolean right = e.getAction() == Action.RIGHT_CLICK_AIR || e.getAction() == Action.RIGHT_CLICK_BLOCK;
        if (right && plugin.clock().millis() - clickedPlayer.getOrDefault(e.getPlayer().getUniqueId(), 0L) < 250) {
            e.setCancelled(true);                                // that click has done its thing already
            return;
        }
        if (right && duels.used(e.getPlayer(), e.getItem())) {
            e.setCancelled(true);
            clickedPlayer.put(e.getPlayer().getUniqueId(), plugin.clock().millis());   // (a click on a block comes twice)
            return;
        }
        if (isMenuItem(e.getItem()) && (e.getAction() == Action.RIGHT_CLICK_AIR || e.getAction() == Action.RIGHT_CLICK_BLOCK)) {
            e.setCancelled(true);
            openMenu(e.getPlayer());
            return;
        }
        // the map's chests, furnaces, item frames... are decoration: nothing to take or put
        if (e.getAction() == Action.RIGHT_CLICK_BLOCK && e.getClickedBlock() != null
                && e.getClickedBlock().getState() instanceof InventoryHolder && !exempt(e.getPlayer())) e.setCancelled(true);
    }

    void openMenu(Player p) {
        if (duels.holds(p)) {
            plugin.messenger().send(p, "duel-kit-locked", Messenger.Channel.ACTIONBAR);
            return;
        }
        if (kitOf.containsKey(p.getUniqueId())) {
            plugin.messenger().send(p, "kitpvp-kit-locked", Messenger.Channel.ACTIONBAR,
                    Placeholder.unparsed("kit", kits.get(kitOf.get(p.getUniqueId())).name()));
            return;
        }
        showMenu(p, null, plugin.messenger().render("kitpvp-menu-title", Messenger.Channel.ACTIONBAR));
    }

    /** The same kits, but the click asks the other player for a duel with it. The compass in the corner: the kit menu after all. */
    void openDuelMenu(Player p, Player other) {
        showMenu(p, other.getUniqueId(), plugin.messenger().render("duel-menu-title", Messenger.Channel.ACTIONBAR, Placeholder.unparsed("other", other.getName())));
    }

    private void showMenu(Player p, UUID duel, Component menuTitle) {
        Menu m = new Menu();
        m.duel = duel;
        int size = Math.max(9, (kits.size() + (duel == null ? 8 : 9)) / 9 * 9);
        m.inv = Bukkit.createInventory(m, size, menuTitle == null ? Component.text("pick a kit") : menuTitle);
        for (Kit k : kits.values()) {
            ItemStack icon = new ItemStack(k.icon());
            ItemMeta meta = icon.getItemMeta();
            meta.displayName(Component.text(k.name(), Brand.GLOW).decoration(TextDecoration.ITALIC, false));
            if (!k.about().isEmpty()) meta.lore(List.of(Component.text(k.about(), Brand.IRON).decoration(TextDecoration.ITALIC, false)));
            icon.setItemMeta(meta);
            // the icon is a picture, not the kit's item: no "When in Main Hand" lines (they showed 1.8's raised base
            // speed on a plain mace, "36.6 Attack Speed"); the about line names what the kit really has
            icon.setData(io.papermc.paper.datacomponent.DataComponentTypes.TOOLTIP_DISPLAY,
                    io.papermc.paper.datacomponent.item.TooltipDisplay.tooltipDisplay()
                            .addHiddenComponents(io.papermc.paper.datacomponent.DataComponentTypes.ATTRIBUTE_MODIFIERS).build());
            m.inv.setItem(m.slots.size(), icon);
            m.slots.add(k.id());
        }
        if (duel != null && !kitOf.containsKey(p.getUniqueId())) {
            ItemStack back = new ItemStack(Material.COMPASS);
            ItemMeta meta = back.getItemMeta();
            Component c = plugin.messenger().render("duel-menu-arena", Messenger.Channel.ACTIONBAR);
            if (c != null) meta.displayName(c.decoration(TextDecoration.ITALIC, false));
            back.setItemMeta(meta);
            m.inv.setItem(size - 1, back);
        }
        p.openInventory(m.inv);
        plugin.testHooks().log("SMPKITPVP", Map.of("event", "menu", "player", p.getName()));
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    void onClick(InventoryClickEvent e) {
        if (!active()) return;
        if (e.getInventory().getHolder() instanceof Menu m) {
            e.setCancelled(true);
            if (e.getClickedInventory() != e.getInventory() || !(e.getWhoClicked() instanceof Player p)) return;
            int slot = e.getSlot();
            if (m.duel != null && slot == e.getInventory().getSize() - 1 && e.getCurrentItem() != null) {
                Bukkit.getScheduler().runTask(plugin, () -> openMenu(p));
                return;
            }
            if (slot < 0 || slot >= m.slots.size()) return;
            String id = m.slots.get(slot);
            Bukkit.getScheduler().runTask(plugin, () -> {
                p.closeInventory();
                if (m.duel != null) duels.ask(p, m.duel, id);
                else giveKit(p, id);
            });
            return;
        }
        if (isMenuItem(e.getCurrentItem()) || isMenuItem(e.getCursor())) e.setCancelled(true);  // the compass stays put
        if (duels.ours(e.getCurrentItem()) || duels.ours(e.getCursor())
                || e.getHotbarButton() >= 0 && e.getWhoClicked() instanceof Player p && duels.ours(p.getInventory().getItem(e.getHotbarButton()))) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    void onDrag(InventoryDragEvent e) {
        if (active() && e.getInventory().getHolder() instanceof Menu) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onOpen(InventoryOpenEvent e) {
        if (!active() || e.getInventory().getHolder() instanceof Menu) return;
        InventoryType t = e.getInventory().getType();
        if (t != InventoryType.PLAYER && t != InventoryType.CRAFTING && e.getPlayer() instanceof Player p && !exempt(p))
            e.setCancelled(true);
    }

    boolean giveKit(Player p, String id) {
        Kit k = kits.get(id);
        if (k == null || kitOf.containsKey(p.getUniqueId()) || duels.holds(p)) return false;
        dress(p, id);
        kitOf.put(p.getUniqueId(), id);
        streaks.usedKit(p.getUniqueId(), id);
        dirty = true;
        plugin.messenger().send(p, "kitpvp-kit", Messenger.Channel.ACTIONBAR, Placeholder.unparsed("kit", k.name()));
        if (streaks.get(p.getUniqueId()).kits.values().stream().mapToLong(Long::longValue).sum() == 1)
            plugin.hints().offerChat(p, "kitpvp-streaks", "hint-kitpvp-streaks");
        plugin.testHooks().log("SMPKITPVP", Map.of("event", "kit", "player", p.getName(), "kit", id));
        return true;
    }

    /** A kit's things and effects, nothing else (the arena and the duels both dress people here). */
    void dress(Player p, String id) {
        Kit k = kits.get(id);
        if (k == null) return;
        p.getInventory().clear();
        for (PotionEffect e : p.getActivePotionEffects()) p.removePotionEffect(e.getType());
        ItemStack[] armor = new ItemStack[4];                    // boots, leggings, chestplate, helmet
        for (KitSpec.Item it : k.armor()) {
            ItemStack s = stack(it);
            if (s == null) continue;
            String n = s.getType().name();
            int slot = n.endsWith("_BOOTS") ? 0 : n.endsWith("_LEGGINGS") ? 1 : n.endsWith("_CHESTPLATE") || n.equals("ELYTRA") ? 2 : 3;
            armor[slot] = s;
        }
        p.getInventory().setArmorContents(armor);
        for (KitSpec.Item it : k.items()) {
            ItemStack s = stack(it);
            if (s == null) continue;
            if (s.getType() == Material.SHIELD && p.getInventory().getItemInOffHand().isEmpty()) p.getInventory().setItemInOffHand(s);
            else p.getInventory().addItem(s);
        }
        for (KitSpec.Effect ef : k.effects()) effect(p, ef);
        p.setFoodLevel(20);
        p.setSaturation(0f);
        p.getInventory().setHeldItemSlot(0);
    }

    boolean hasKit(Player p) {
        return kitOf.containsKey(p.getUniqueId());
    }

    String kitName(String id) {
        return kits.containsKey(id) ? kits.get(id).name() : id;
    }

    void duelCounted(UUID winner, UUID loser) {
        streaks.get(winner).duelWins++;
        streaks.get(loser).duelLosses++;
        dirty = true;
        for (UUID id : List.of(winner, loser)) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) sidebar(p);
        }
    }

    private ItemStack stack(KitSpec.Item it) {
        Material m = Material.matchMaterial(it.material());
        if (m == null || !m.isItem()) {
            plugin.getLogger().warning("kitpvp: unknown item " + it.material());
            return null;
        }
        ItemStack s = new ItemStack(m, it.count());
        it.enchants().forEach((name, lvl) -> {
            Enchantment en = Registry.ENCHANTMENT.get(NamespacedKey.minecraft(name));
            if (en == null) plugin.getLogger().warning("kitpvp: unknown enchantment " + name);
            else s.addUnsafeEnchantment(en, lvl);
        });
        ItemMeta meta = s.getItemMeta();
        if (meta != null && m.getMaxDurability() > 0) {
            meta.setUnbreakable(true);                             // no repairs in an arena
            s.setItemMeta(meta);
        }
        return s;
    }

    private void effect(Player p, KitSpec.Effect ef) {
        PotionEffectType t = Registry.EFFECT.get(NamespacedKey.minecraft(ef.type()));
        if (t == null) {
            plugin.getLogger().warning("kitpvp: unknown effect " + ef.type());
            return;
        }
        p.addPotionEffect(new PotionEffect(t, ef.seconds() == 0 ? PotionEffect.INFINITE_DURATION : ef.seconds() * 20, ef.amplifier(),
                false, false, true));
    }

    // ------------------------------------------------------------------ fighting
    private static Player attacker(Entity damager) {
        if (damager instanceof Player p) return p;
        if (damager instanceof Projectile pr && pr.getShooter() instanceof Player p) return p;
        return null;
    }

    /**
     * No shooting out of the safe zone (owner, 2026-12-05): arrows from spawn already did no damage (onHit), but a
     * wind charge's burst pushes people without a damage event, so ledge kills from safety were possible. Bows and
     * crossbows keep their arrow/charge; thrown items (wind charges, tridents, snowballs, pearls) aren't used up.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onShoot(org.bukkit.event.entity.EntityShootBowEvent e) {
        if (active() && e.getEntity() instanceof Player p && duels.holds(p) && duels.mayShoot(p)) return;
        if (active() && e.getEntity() instanceof Player p && !exempt(p) && (duels.holds(p) || inZone(p.getLocation()))) {
            e.setCancelled(true);
            e.setConsumeItem(false);
            p.updateInventory();
            nag(p, "kitpvp-safe");
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onThrow(com.destroystokyo.paper.event.player.PlayerLaunchProjectileEvent e) {
        Player p = e.getPlayer();
        if (active() && duels.holds(p) && duels.mayShoot(p)) return;
        if (active() && !exempt(p) && (duels.holds(p) || inZone(p.getLocation()))) {
            e.setShouldConsume(false);
            e.setCancelled(true);
            p.updateInventory();
            nag(p, "kitpvp-safe");
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onHit(EntityDamageByEntityEvent e) {
        if (!active()) return;
        Player by = attacker(e.getDamager());
        if (!(e.getEntity() instanceof Player victim)) {
            if (by != null && !exempt(by)) e.setCancelled(true);           // armour stands, frames, paintings: decoration
            return;
        }
        if (by == null || by.equals(victim)) return;
        if (duels.holds(victim) || duels.holds(by)) {            // no word of a duel gets into the arena's tags and streaks
            if (!duels.mayHit(by, victim)) e.setCancelled(true);
            return;
        }
        if (inZone(victim.getLocation()) || inZone(by.getLocation()) || !kitOf.containsKey(by.getUniqueId())) {
            e.setCancelled(true);
            nag(by, "kitpvp-safe");
            return;
        }
        streaks.hit(victim.getUniqueId(), by.getUniqueId(), plugin.clock().millis());
        if (spawnTimers.containsKey(victim.getUniqueId())) {
            cancelSpawnTimer(victim);
            nag(victim, "kitpvp-spawn-cancel");
        }
    }

    /** Nothing hurts in the safe zone (falls, a stray wind charge). */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onDamage(EntityDamageEvent e) {
        if (active() && e.getEntity() instanceof Player d && duels.holds(d)) {
            duels.damaged(e, d);
            return;
        }
        if (active() && e.getEntity() instanceof Player p && inZone(p.getLocation())
                && e.getCause() != EntityDamageEvent.DamageCause.KILL && e.getCause() != EntityDamageEvent.DamageCause.VOID) e.setCancelled(true);
    }

    /** No advancements here: a kit put on by the server is no achievement, and the "Suit Up" pop-up covers the map just as a fight starts.
     *  Only those with an entry of their own: the hidden recipe ones ask again every tick until they are granted. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onAdvancement(com.destroystokyo.paper.event.player.PlayerAdvancementCriterionGrantEvent e) {
        if (active() && e.getAdvancement().getDisplay() != null) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onHanging(HangingBreakByEntityEvent e) {
        if (active() && !(e.getRemover() instanceof Player p && exempt(p))) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onEntityUse(PlayerInteractEntityEvent e) {
        if (!active() || exempt(e.getPlayer())) return;
        if (!(e.getRightClicked() instanceof Player other)) e.setCancelled(true);
        else if (e.getHand() == EquipmentSlot.HAND && duels.clicked(e.getPlayer(), other)) {
            e.setCancelled(true);
            clickedPlayer.put(e.getPlayer().getUniqueId(), plugin.clock().millis());
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onStand(PlayerArmorStandManipulateEvent e) {
        if (active() && !exempt(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onDeath(PlayerDeathEvent e) {
        if (!active()) return;
        e.getDrops().clear();
        e.setDroppedExp(0);
        e.setKeepInventory(false);
        Player p = e.getPlayer();
        if (duels.died(p)) return;
        kitOf.remove(p.getUniqueId());
        died(p, p.getKiller(), false);
    }

    private void died(Player p, Player direct, boolean loggedOut) {
        Streaks.Outcome o = streaks.death(p.getUniqueId(), direct == null ? null : direct.getUniqueId(), plugin.clock().millis());
        dirty = true;
        p.setGlowing(false);
        Player killer = o.killer() == null ? null : Bukkit.getPlayer(o.killer());
        String killerName = o.killer() == null ? "" : killer != null ? killer.getName() : streaks.get(o.killer()).name;
        if (o.bountyClaimed() > 0) {
            String key = o.killer() == null ? "kitpvp-bounty-lost" : "kitpvp-bounty-claimed";
            broadcast(key, Placeholder.unparsed("player", p.getName()), Placeholder.unparsed("killer", killerName),
                    Placeholder.unparsed("n", Integer.toString(o.bountyClaimed())));
        }
        if (!loggedOut) plugin.messenger().send(p, o.killer() == null ? "kitpvp-died" : "kitpvp-killed-by", Messenger.Channel.ACTIONBAR,
                Placeholder.unparsed("killer", killerName));
        if (killer != null) {
            int regen = cfg().getInt("kill-regen-seconds");
            if (regen > 0) killer.addPotionEffect(new PotionEffect(PotionEffectType.REGENERATION, regen * 20, 1, false, false, true));
            plugin.messenger().send(killer, "kitpvp-kill", Messenger.Channel.ACTIONBAR, Placeholder.unparsed("victim", p.getName()),
                    Placeholder.unparsed("n", Integer.toString(o.killerStreak())));
            reward(killer, o.killerStreak());
            if (o.announce()) broadcast("kitpvp-streak", Placeholder.unparsed("player", killer.getName()),
                    Placeholder.unparsed("n", Integer.toString(o.killerStreak())));
            if (o.bountyUp()) {
                killer.setGlowing(true);
                broadcast("kitpvp-bounty-up", Placeholder.unparsed("player", killer.getName()),
                        Placeholder.unparsed("n", Integer.toString(o.killerStreak())));
            }
            if (o.killerStreak() == 3) plugin.hints().offer(killer, "kitpvp-bounty");
            sidebar(killer);
        }
        plugin.testHooks().log("SMPKITPVP", Map.of("event", "death", "player", p.getName(), "killer", killerName,
                "streak", o.killerStreak(), "claimed", o.bountyClaimed(), "loggedOut", loggedOut));
        if (p.isOnline()) sidebar(p);
    }

    private void reward(Player p, int streak) {
        for (KitSpec.Item it : rewardItems.getOrDefault(streak, List.of())) {
            ItemStack s = stack(it);
            if (s != null) p.getInventory().addItem(s);
        }
        for (KitSpec.Effect ef : rewardEffects.getOrDefault(streak, List.of())) effect(p, ef);
        if (rewardItems.containsKey(streak) || rewardEffects.containsKey(streak))
            plugin.messenger().send(p, "kitpvp-reward", Messenger.Channel.CHAT, Placeholder.unparsed("n", Integer.toString(streak)));
    }

    private void broadcast(String key, TagResolver... values) {
        for (Player o : Bukkit.getOnlinePlayers()) plugin.messenger().send(o, key, Messenger.Channel.CHAT, values);
        Component c = plugin.messenger().render(key, Messenger.Channel.CHAT, values);
        if (c != null) Bukkit.getConsoleSender().sendMessage(c);
    }

    // ------------------------------------------------------------------ the arena stays as built
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onDrop(PlayerDropItemEvent e) {
        if (active() && !exempt(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onSwap(PlayerSwapHandItemsEvent e) {
        if (active() && (isMenuItem(e.getMainHandItem()) || isMenuItem(e.getOffHandItem())
                || duels.ours(e.getMainHandItem()) || duels.ours(e.getOffHandItem()))) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onPickup(EntityPickupItemEvent e) {
        if (active() && e.getEntity() instanceof Player p && !exempt(p)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onArrow(PlayerPickupArrowEvent e) {
        if (active()) e.setCancelled(true);
    }

    /** No food to manage: hunger never drops (golden apples still eat). Saturation stays 0, so regen is the slow kind. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onFood(FoodLevelChangeEvent e) {
        if (active() && e.getEntity() instanceof Player p && e.getFoodLevel() < p.getFoodLevel()) e.setCancelled(true);
    }

    // ------------------------------------------------------------------ sidebar
    private void sidebar(Player p) {
        if (!cfg().getBoolean("sidebar")) return;
        Scoreboard sb = p.getScoreboard();
        if (sb == Bukkit.getScoreboardManager().getMainScoreboard()) {
            sb = Bukkit.getScoreboardManager().getNewScoreboard();
            p.setScoreboard(sb);
        }
        Objective o = sb.getObjective("kitpvp");
        if (o == null) {
            o = sb.registerNewObjective("kitpvp", org.bukkit.scoreboard.Criteria.DUMMY, Component.text("kitpvp", Brand.GLOW));
            o.setDisplaySlot(DisplaySlot.SIDEBAR);
        }
        Streaks.Record r = streaks.get(p.getUniqueId());
        o.getScore("kills").setScore((int) Math.min(Integer.MAX_VALUE, r.kills));
        o.getScore("deaths").setScore((int) Math.min(Integer.MAX_VALUE, r.deaths));
        o.getScore("streak").setScore(r.streak);
        o.getScore("best").setScore((int) Math.min(Integer.MAX_VALUE, r.best));
        if (r.duelWins > 0) o.getScore("duels won").setScore((int) Math.min(Integer.MAX_VALUE, r.duelWins));
    }

    // ------------------------------------------------------------------ commands
    /** The SMP's player commands mean nothing here: only /kit, /spawn (and vanilla chat commands) are left. */
    private static final Set<String> SMP_ONLY = Set.of("flair", "stats", "warp", "vault", "trade", "image", "go");
    /** All a player sees here besides vanilla's chat commands. */
    private static final Set<String> OWN_COMMANDS = Set.of("kit", "spawn");

    @EventHandler(priority = EventPriority.HIGHEST)
    void onCommandTree(PlayerCommandSendEvent e) {
        if (active() && !e.getPlayer().hasPermission("smppolish.admin"))
            e.getCommands().removeIf(c -> !fun.cuzzilla.smp.polish.core.CommandNames.sideServerShows(c, OWN_COMMANDS));
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    void onCommand(PlayerCommandPreprocessEvent e) {
        if (!active() || e.getPlayer().hasPermission("smppolish.admin")) return;
        String cmd = fun.cuzzilla.smp.polish.core.CommandNames.base(e.getMessage());  // "/smppolish:vault" too
        if (SMP_ONLY.contains(cmd)) {
            e.setCancelled(true);
            plugin.messenger().send(e.getPlayer(), "kitpvp-not-here", Messenger.Channel.CHAT);
        }
    }

    LiteralCommandNode<CommandSourceStack> kitNode() {
        return Commands.literal("kit")
                .requires(s -> active() && s.getExecutor() instanceof Player)
                .executes(c -> {
                    openMenu((Player) c.getSource().getExecutor());
                    return SINGLE_SUCCESS;
                })
                .build();
    }

    /** /spawn: a few seconds standing still (no hits), then back to spawn without a kit. Refused mid-fight. */
    LiteralCommandNode<CommandSourceStack> spawnNode() {
        return Commands.literal("spawn")
                .requires(s -> active() && s.getExecutor() instanceof Player)
                .executes(c -> {
                    Player p = (Player) c.getSource().getExecutor();
                    if (duels.holds(p)) {
                        duels.spawnCommand(p);
                        return SINGLE_SUCCESS;
                    }
                    if (!kitOf.containsKey(p.getUniqueId())) {
                        p.teleport(spawn());
                        return SINGLE_SUCCESS;
                    }
                    if (streaks.tagged(p.getUniqueId(), plugin.clock().millis())) {
                        plugin.messenger().send(p, "kitpvp-spawn-fight", Messenger.Channel.ACTIONBAR);
                        return 0;
                    }
                    startSpawnTimer(p);
                    return SINGLE_SUCCESS;
                })
                .build();
    }

    private void startSpawnTimer(Player p) {
        cancelSpawnTimer(p);
        int[] left = {Math.max(0, cfg().getInt("spawn-seconds"))};
        BukkitTask[] task = new BukkitTask[1];
        task[0] = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            if (!p.isOnline()) {
                cancelSpawnTimer(p);
                return;
            }
            if (left[0] <= 0) {
                cancelSpawnTimer(p);
                reset(p, true);
                return;
            }
            plugin.messenger().send(p, "kitpvp-spawn-wait", Messenger.Channel.ACTIONBAR, Placeholder.unparsed("n", Integer.toString(left[0])));
            left[0]--;
        }, 0, 20);
        spawnTimers.put(p.getUniqueId(), task[0]);
        spawnFrom.put(p.getUniqueId(), p.getLocation());
    }

    void cancelSpawnTimer(Player p) {
        spawnFrom.remove(p.getUniqueId());
        BukkitTask t = spawnTimers.remove(p.getUniqueId());
        if (t != null) t.cancel();
    }

    /**
     * /kitpvp setspawn | radius &lt;n&gt; | zone pos1|pos2|clear (ops; hidden from players): mark the spawn + safe zone
     * in-game, kept in kitpvp-spot.yml. A zone box (two corner blocks you stand on) replaces the circle; clear = circle again.
     */
    LiteralCommandNode<CommandSourceStack> adminNode() {
        return Commands.literal("kitpvp")
                .requires(s -> active() && s.getSender().hasPermission("smppolish.admin"))
                .then(Commands.literal("setspawn").requires(s -> s.getExecutor() instanceof Player).executes(c -> {
                    Player p = (Player) c.getSource().getExecutor();
                    Location l = p.getLocation();
                    spot = new Location(l.getWorld(), l.getBlockX() + 0.5, l.getY(), l.getBlockZ() + 0.5, Math.round(l.getYaw() / 45f) * 45f, 0);
                    saveSpot();
                    p.sendMessage(Brand.tag().append(Component.text(" kitpvp spawn set: " + fmt(spot), Brand.IRON)));
                    return SINGLE_SUCCESS;
                }))
                .then(Commands.literal("radius").then(Commands.argument("blocks", IntegerArgumentType.integer(2, 64)).executes(c -> {
                    radius = IntegerArgumentType.getInteger(c, "blocks");
                    saveSpot();
                    c.getSource().getSender().sendMessage(Brand.tag().append(Component.text(" kitpvp safe zone radius: " + (int) radius
                            + (zone != null ? " (not used: a zone box is set, /kitpvp zone clear)"
                            : line != null && line.isPlatform() ? " (not used: the spawn's platform is the zone)" : ""), Brand.IRON)));
                    return SINGLE_SUCCESS;
                })))
                .then(Commands.literal("zone")
                        .then(Commands.literal("pos1").executes(c -> {
                            if (!(c.getSource().getExecutor() instanceof Player p)) {
                                c.getSource().getSender().sendMessage("kitpvp zone pos1: stand on the corner block in-game");
                                return 0;
                            }
                            zoneCorner.put(p.getUniqueId(), new int[]{p.getLocation().getBlockX(), p.getLocation().getBlockZ()});
                            p.sendMessage(Brand.tag().append(Component.text(" kitpvp zone corner 1: " + p.getLocation().getBlockX() + " "
                                    + p.getLocation().getBlockZ() + " · now stand on the opposite corner: /kitpvp zone pos2", Brand.IRON)));
                            return SINGLE_SUCCESS;
                        }))
                        .then(Commands.literal("pos2").executes(c -> {
                            if (!(c.getSource().getExecutor() instanceof Player p)) {
                                c.getSource().getSender().sendMessage("kitpvp zone pos2: stand on the corner block in-game");
                                return 0;
                            }
                            int[] a = zoneCorner.remove(p.getUniqueId());
                            if (a == null) {
                                p.sendMessage(Brand.tag().append(Component.text(" kitpvp: first /kitpvp zone pos1 on one corner", Brand.EMBER)));
                                return 0;
                            }
                            int bx = p.getLocation().getBlockX(), bz = p.getLocation().getBlockZ();
                            zone = new int[]{Math.min(a[0], bx), Math.min(a[1], bz), Math.max(a[0], bx), Math.max(a[1], bz)};
                            saveSpot();
                            p.sendMessage(Brand.tag().append(Component.text(" kitpvp safe zone: " + zone[0] + " " + zone[1] + " to "
                                    + zone[2] + " " + zone[3] + " (" + (zone[2] - zone[0] + 1) + " x " + (zone[3] - zone[1] + 1)
                                    + " blocks, any height)", Brand.IRON)));
                            if (spot != null && !inZone(spot)) p.sendMessage(Brand.tag().append(Component.text(
                                    " careful: the spawn (" + fmt(spot) + ") is outside this box · /kitpvp setspawn inside it", Brand.EMBER)));
                            return SINGLE_SUCCESS;
                        }))
                        .then(Commands.literal("clear").executes(c -> {
                            zone = null;
                            saveSpot();
                            c.getSource().getSender().sendMessage(Brand.tag().append(Component.text(
                                    " kitpvp safe zone: " + (line != null && line.isPlatform() ? "the spawn's platform (" + line.blocks() + " blocks)"
                                            : "the circle again (radius " + (int) radius + ")"), Brand.IRON)));
                            return SINGLE_SUCCESS;
                        })))
                .build();
    }

    private void saveSpot() {
        drawLine();
        YamlConfiguration y = new YamlConfiguration();
        y.set("spawn", String.format(Locale.ROOT, "%.1f %.1f %.1f %.0f", spot.getX(), spot.getY(), spot.getZ(), spot.getYaw()));
        y.set("safe-radius", radius);
        if (zone != null) y.set("zone", zone[0] + " " + zone[1] + " " + zone[2] + " " + zone[3]);
        try {
            y.save(new File(plugin.getDataFolder(), SPOT_FILE));
        } catch (IOException e) {
            plugin.getLogger().log(Level.WARNING, "kitpvp: could not save " + SPOT_FILE, e);
        }
    }
}
