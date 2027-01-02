package fun.cuzzilla.smp.polish;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.tree.LiteralCommandNode;
import fun.cuzzilla.smp.polish.core.CommandNames;
import fun.cuzzilla.smp.polish.core.race.Lobby;
import fun.cuzzilla.smp.polish.core.race.Records;
import java.io.File;
import java.io.IOException;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.GameRules;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerCommandSendEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/**
 * Racing (owner 2026-12-22/23, docs/RACING-PLAN.md): the cars' side server, its OWN small Paper (compose service
 * "race", Server Links → /race/). Players stand in a lobby pad in the void with one hotbar item, the race menu (track →
 * mode → car); they never type a command. The tracks, the timing, the sessions and the race cars come in later
 * milestones (the pure logic in core/race/); this is the server around them: the lobby, the menu item, the welcome and
 * hints, the side-server house rules (no SMP commands, nothing to drop, pick up, eat or hurt), and the ops' /race.
 *
 * Active only with {@code race.server: true} (race/polish.yml): everywhere else every handler returns at once and
 * nothing is built, registered or changed.
 */
final class Racing implements Listener {
    /** The lobby floor's top (feet) height: the world is a void, the lobby pad sits here around x 0, z 0. */
    static final int LOBBY_Y = 64;

    private final SmpPolish plugin;
    private final NamespacedKey menuKey;
    /**
     * Marks an item a driver may use at the wheel (owner 12-24: the race menu did nothing while seated). Our client
     * swallows every use click of whoever has the wheel (SmpCarNet: both hands on the wheel) but for an item carrying
     * this (custom_data PublicBukkitValues "smppolish:wheel-use"), which it uses as a plain item use, never on what the
     * crosshair points at. Only the race menu and the restart item have it.
     */
    private final NamespacedKey wheelKey;
    private Location lobby;
    /** Last "fell off" note per player (the void rescue can fire on consecutive moves). */
    private final Map<UUID, Long> lastNag = new HashMap<>();
    /** Personal bests, track records, race counts (race-records.json in the plugin's folder). */
    private Records records = Records.memory();
    /** Track id → display name, for the tracks built on this server. */
    private final Map<String, String> trackNames = new LinkedHashMap<>();

    static final String RECORDS_FILE = "race-records.json";
    /** The race cars (null when the cars are off here: cars.enabled false). */
    private RaceCars cars;
    /** The one place race cars' server-owned values change (the grid hold; null with the cars off). */
    private RaceMods mods;
    /** The tracks in the world, the racing and its screens (null with the cars off). */
    private RaceWorld world;
    private RaceGame game;
    private RaceMenus menus;

    RaceGame game() {
        return game;
    }

    RaceMenus menus() {
        return menus;
    }

    RaceCars cars() {
        return cars;
    }

    Racing(SmpPolish plugin) {
        this.plugin = plugin;
        this.menuKey = new NamespacedKey(plugin, "race-menu");
        this.wheelKey = new NamespacedKey(plugin, "wheel-use");
        if (!active()) return;
        plugin.inputs().onChange(name -> {
            if (plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, () -> {
                Player p = Bukkit.getPlayerExact(name);
                if (p != null) renameItems(p);
            });
        });
        // the race cars' rules, now (onEnable): before any car can exist, so CarNet's placeholder never governs one here
        if (plugin.carNet().on()) {
            cars = new RaceCars(plugin, plugin.carNet());
            mods = new RaceMods(plugin.carNet());
            world = new RaceWorld(plugin);
            game = new RaceGame(plugin, this, world, cars, mods);
            menus = new RaceMenus(plugin, this, game);
            cars.onMenu = (b, p) -> {
                RaceRun r = game.run(p);
                if (r != null && r.body == b) menus.carMenu(p, r);
            };
        }
        records = Records.load(new File(plugin.getDataFolder(), RECORDS_FILE).toPath(), plugin.clock().millis());
        if (records.broken() != null)
            plugin.getLogger().warning("race: the records file was unreadable, set aside as " + records.broken() + "; starting empty");
        Bukkit.getScheduler().runTask(plugin, () -> {
            setUp(Bukkit.getWorlds().get(0));
            if (world != null) {
                world.load(Bukkit.getWorlds().get(0), Math.max(1, cfg().getInt("instances")), cfg().getBoolean("drift-trial"), cfg().getStringList("tracks-off"));
                for (RaceWorld.Track t : world.tracks().values()) trackName(t.id, t.name);
                game.layouts();
            }
            for (Player p : Bukkit.getOnlinePlayers()) toLobby(p);
            plugin.getLogger().info("race: lobby at " + LOBBY_Y + ", menu item " + menuMaterial().getKey().getKey());
        });
        plugin.testHooks().state("race", a -> {
            Map<String, Object> players = new LinkedHashMap<>();
            for (Player p : Bukkit.getOnlinePlayers()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("x", p.getX());
                m.put("y", p.getY());
                m.put("z", p.getZ());
                m.put("menuItem", slotOfMenuItem(p));
                var holder = p.getOpenInventory().getTopInventory().getHolder();
                RaceMenus.Shown shown = menus == null ? null : menus.shown(p);
                m.put("menuOpen", holder instanceof Menu || shown != null);
                m.put("screen", shown == null ? "" : shown.kind());
                m.put("buttons", shown == null ? List.of() : shown.buttons());
                m.put("mode", p.getGameMode().name());
                players.put(p.getName(), m);
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("active", true);
            out.put("lobby", List.of(lobby == null ? 0 : lobby.getX(), lobby == null ? 0 : lobby.getY(), lobby == null ? 0 : lobby.getZ()));
            out.put("players", players);
            return out;
        });
    }

    boolean active() {
        return plugin.settings().on("race.server");
    }

    /** `smppolish reload`: the medal times as the config has them now. The records don't notice. */
    void reloaded() {
        if (game != null && !world.tracks().isEmpty()) game.readMedals();
        if (game != null) game.drift.reloaded();
    }

    /** The medal times in force, for the operator's report (tools/race_laps.py): track → car → [gold, silver, bronze]. */
    void writeMedalTimes(Map<String, Map<String, fun.cuzzilla.smp.polish.core.race.Medals.Times>> times) {
        Map<String, Map<String, List<Double>>> out = new java.util.TreeMap<>();
        times.forEach((t, cars) -> cars.forEach((c, x) -> out.computeIfAbsent(t, k -> new java.util.TreeMap<>()).put(c, List.of(x.gold(), x.silver(), x.bronze()))));
        try {
            java.nio.file.Files.writeString(new File(plugin.getDataFolder(), "race-medal-times.json").toPath(), new com.google.gson.Gson().toJson(out));
        } catch (java.io.IOException e) {
            plugin.getLogger().warning("race: race-medal-times.json couldn't be written: " + e.getMessage());
        }
    }

    /** The smp's own private file ($SMP_RACE_SHARED; this server's private file is a public one): the hype lines and medal times are read from it too. */
    static File sharedFile() {
        return new File(System.getenv().getOrDefault("SMP_RACE_SHARED", "/smp-private/polish.yml"));
    }

    static org.bukkit.configuration.file.YamlConfiguration shared() {
        File f = sharedFile();
        return f.isFile() ? org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(f) : new org.bukkit.configuration.file.YamlConfiguration();
    }

    // ------------------------------------------------------------------ records

    Records records() {
        return records;
    }

    /** Class id → its cars (config race.classes), in order. */
    Map<String, List<String>> classes() {
        Map<String, List<String>> out = new LinkedHashMap<>();
        ConfigurationSection c = section("classes");
        if (c != null) for (String k : c.getKeys(false)) out.put(k, List.copyOf(c.getStringList(k)));
        return out;
    }

    /** Car id → its class. */
    Map<String, String> classOf() {
        Map<String, String> out = new HashMap<>();
        classes().forEach((cls, cars) -> cars.forEach(car -> out.put(car, cls)));
        return out;
    }

    /** Track id → display name for the stats page: the built tracks first, then any other track with records. */
    Map<String, String> statsTracks() {
        Map<String, String> out = new LinkedHashMap<>(trackNames);
        for (String id : records.tracks().keySet()) out.putIfAbsent(id, id);
        return out;
    }

    /** Somebody drove since the records were last saved. */
    private boolean droveSinceSave;
    /** Track each player last picked in the race menu. Main thread. */
    private final Map<UUID, String> pickedTrack = new HashMap<>();

    String pickedTrack(Player p) {
        return pickedTrack.get(p.getUniqueId());
    }

    /** The track and car each player last drove a time trial in (the menu's "time trial (last track)"). */
    private final Map<UUID, String[]> lastTrial = new HashMap<>();

    void lastTrial(Player p, String track, String car) {
        lastTrial.put(p.getUniqueId(), new String[] {track, car});
    }

    /** Their last time trial this session, else the track and car of their most recent best lap; null: none. */
    String[] lastTrial(Player p) {
        String[] t = lastTrial.get(p.getUniqueId());
        if (t != null) return t;
        String uuid = p.getUniqueId().toString();
        Records.Best newest = null;
        String[] at = null;
        for (var e : records.tracks().entrySet())
            for (String car : e.getValue()) {
                Records.Best b = records.personal(e.getKey(), car, uuid);
                if (b != null && (newest == null || b.at() > newest.at())) {
                    newest = b;
                    at = new String[] {e.getKey(), car};
                }
            }
        return at;
    }

    void picked(Player p, String track) {
        pickedTrack.put(p.getUniqueId(), track);
    }

    void trackName(String id, String name) {
        trackNames.put(id, name);
    }

    /**
     * A valid lap or race time by the server's clock, on its own board: kept if it is a best, saved, and a new track record (for
     * the car's class when it is one, else for the car) posts one line to Discord when race.record-posts is on
     * (laps only, not race times).
     */
    Records.Result lap(Player p, String track, String car, double lap, double[] splits) {
        return best(Records.Board.TRIAL, p, track, car, lap, splits, null, Double.NaN, false);
    }

    /**
     * {@link #lap(Player, String, String, double, double[])} with the lap's path (PoseTrace) and its ratio to the car's
     * reference lap, and whether it was driven changing gear by hand: logged for ops on every best and record (anti-cheat is a hint for a human, never an automatic flag).
     */
    Records.Result best(Records.Board board, Player p, String track, String car, double lap, double[] splits, String trace, double refRatio, boolean manual) {
        Records.Result r = records.submit(board, track, car, classOf(), p.getUniqueId().toString(), p.getName(), lap, splits,
                plugin.clock().millis(), trace, manual);
        if (r.any())
            plugin.getLogger().info(String.format(java.util.Locale.ROOT, "race: %s %s %s %s %s %.3f (%s reference)",
                    board.label, r.carRecord() ? "record" : "best", track, car, p.getName(), lap,
                    Double.isNaN(refRatio) ? "no" : String.format(java.util.Locale.ROOT, "%.3f ×", refRatio)));
        if (r.any()) save();
        if (board != Records.Board.DISTANCE && (r.classRecord() || r.carRecord()) && cfg().getBoolean("record-posts") && plugin.relay() != null)
            plugin.relay().record(p.getName(), trackNames.getOrDefault(track, track), car,
                    r.classRecord() ? classOf().get(car) : null, lap, board);
        return r;
    }

    /** The race menu is open: what it's for, and once, to who had times before the cars were changed, why they are gone. */
    void menuHints(Player p) {
        plugin.hints().offerAfterScreen(p, "race-menu");
        if (records.startedOver(p.getUniqueId().toString())) plugin.hints().offerAfterScreen(p, "race-fresh-times");
    }

    /** Blocks somebody really drove on a track. */
    void drove(UUID id, String name, double blocks) {
        if (!(blocks > 0)) return;
        records.drove(id.toString(), name, blocks);
        droveSinceSave = true;
    }

    /** The distance of the cars on the track too, saved when there is any: every few minutes, so a crash costs no more than that. */
    void keepDistance() {
        if (game != null) game.keepDistance();
        if (droveSinceSave) save();
    }

    void shutdown() {
        keepDistance();
        if (game != null) game.drift.finish.clear();
    }

    void save() {
        droveSinceSave = false;
        try {
            records.save();
        } catch (IOException e) {
            plugin.getLogger().warning("race: could not save the records: " + e.getMessage());
        }
    }

    /**
     * The race section of the merged config. Read scalars WITHOUT an explicit default (getInt(path), not getInt(path, d):
     * an explicit default skips the public layer) and sub-sections through {@link #section}.
     */
    private ConfigurationSection cfg() {
        return plugin.settings().merged().getConfigurationSection("race");
    }

    /**
     * race.{@code path} as a section: the private file's if it has keys, else the shipped one. On the racing server the
     * private polish.yml has its own race: section, and a merged section's getKeys leaves the public defaults out (the
     * e2e of 2026-12-23 found no classes, so no cars, that way).
     */
    ConfigurationSection section(String path) {
        return section(plugin.settings().merged(), "race." + path);
    }

    static ConfigurationSection section(org.bukkit.configuration.Configuration merged, String path) {
        ConfigurationSection own = merged.isSet(path) ? merged.getConfigurationSection(path) : null;
        if (own != null && !own.getKeys(false).isEmpty()) return own;
        return merged.getDefaults() == null ? own : merged.getDefaults().getConfigurationSection(path);
    }

    // ------------------------------------------------------------------ the world

    private void setUp(World w) {
        w.setGameRule(GameRules.ADVANCE_TIME, false);
        w.setGameRule(GameRules.ADVANCE_WEATHER, false);
        w.setGameRule(GameRules.SPAWN_MOBS, false);
        w.setGameRule(GameRules.MOB_GRIEFING, false);
        w.setGameRule(GameRules.RANDOM_TICK_SPEED, 0);
        w.setGameRule(GameRules.IMMEDIATE_RESPAWN, true);
        w.setGameRule(GameRules.KEEP_INVENTORY, true);
        w.setGameRule(GameRules.FALL_DAMAGE, false);
        w.setGameRule(GameRules.SHOW_ADVANCEMENT_MESSAGES, false);
        w.setGameRule(GameRules.SHOW_DEATH_MESSAGES, false);
        w.setTime(cfg().getLong("time"));
        w.setStorm(false);
        for (Lobby.Block b : Lobby.blocks()) {
            Material m = Material.matchMaterial(b.type());
            if (m == null) continue;
            w.getBlockAt(b.x(), LOBBY_Y + b.y(), b.z()).setType(m, false);
        }
        lobby = new Location(w, 0.5, LOBBY_Y, 0.5, cfg().getInt("lobby-yaw"), 0);
        w.setSpawnLocation(lobby);
    }

    Location lobby() {
        return lobby != null ? lobby.clone() : Bukkit.getWorlds().get(0).getSpawnLocation();
    }

    /** Ops keep their own game mode and may roam (building, checking a track). */
    private static boolean exempt(Player p) {
        return p.hasPermission("smppolish.admin") && p.getGameMode() != GameMode.ADVENTURE;
    }

    /** On foot in the lobby: healed, fed, the race menu in the middle of the hotbar, nothing else. */
    void toLobby(Player p) {
        if (game != null) {
            RaceRun run = game.run(p);
            if (run != null && !run.ending) game.end(run, false, "sent to the lobby");
        }
        onFoot(p);
    }

    /**
     * The lobby part of {@link #toLobby} without ending the player's run: a driver who has finished a race waits there,
     * the race's HUD and results still theirs (RaceGame.finishedOff).
     */
    void onFoot(Player p) {
        if (cars != null) {
            if (p.isInsideVehicle()) plugin.carNet().eject(p);   // never refused (a running race asks first)
            CarNet.Body car = cars.carOf(p);
            if (car != null) {
                mods.forget(car);
                cars.remove(car);                                // back in the lobby: their race car goes
            }
        }
        if (!exempt(p)) p.setGameMode(GameMode.ADVENTURE);
        p.getInventory().clear();
        p.setItemOnCursor(null);
        var max = p.getAttribute(Attribute.MAX_HEALTH);
        p.setHealth(max == null ? 20 : max.getValue());
        p.setFoodLevel(20);
        p.setSaturation(5f);
        p.setFireTicks(0);
        p.setFallDistance(0);
        giveMenuItem(p, false);
        p.resetPlayerTime();                                     // (a night track set the player's own: RaceGame.spawn)
        p.teleport(lobby());
    }

    // ------------------------------------------------------------------ the race menu item

    static final int MENU_SLOT = 4;

    private Material menuMaterial() {
        Material m = Material.matchMaterial(java.util.Objects.toString(cfg().getString("menu-item"), "clock"));
        return m == null || !m.isItem() ? Material.CLOCK : m;
    }

    void giveMenuItem(Player p, boolean atWheel) {
        ItemStack it = new ItemStack(menuMaterial());
        ItemMeta meta = it.getItemMeta();
        meta.displayName(itemName(p, atWheel ? "race-menu-item-wheel" : "race-menu-item"));
        meta.getPersistentDataContainer().set(menuKey, PersistentDataType.BYTE, (byte) 1);
        meta.getPersistentDataContainer().set(wheelKey, PersistentDataType.BYTE, (byte) 1);
        it.setItemMeta(meta);
        p.getInventory().setItem(MENU_SLOT, it);
        p.getInventory().setHeldItemSlot(MENU_SLOT);
    }

    static final int RESTART_SLOT = 3;

    /**
     * The time trial's restart item (car-nerd review G4 item 10): one tap on a phone restarts the lap (flying on a
     * circuit, from the start on a sprint), the same as the car menu's first button. Beside the menu item.
     */
    void giveRestartItem(Player p) {
        ItemStack it = new ItemStack(Material.SPECTRAL_ARROW);   // (not a second clock beside the menu's)
        ItemMeta meta = it.getItemMeta();
        meta.displayName(itemName(p, "race-restart-item"));
        meta.getPersistentDataContainer().set(menuKey, PersistentDataType.BYTE, (byte) 2);
        meta.getPersistentDataContainer().set(wheelKey, PersistentDataType.BYTE, (byte) 1);
        it.setItemMeta(meta);
        p.getInventory().setItem(RESTART_SLOT, it);
    }

    /** With the button this player has (Messenger.keyFor). */
    private Component itemName(Player p, String key) {
        Component name = plugin.messenger().render(plugin.messenger().keyFor(p, key), Messenger.Channel.ACTIONBAR);
        return (name == null ? Component.text(key) : name).decoration(TextDecoration.ITALIC, false);
    }

    /** The items are handed out on joining, before the device is known: they get its words as soon as it is. */
    private void renameItems(Player p) {
        for (int i = 0; i < 9; i++) {
            ItemStack it = p.getInventory().getItem(i);
            if (!isMenuItem(it)) continue;
            ItemMeta meta = it.getItemMeta();
            meta.displayName(itemName(p, isRestartItem(it) ? "race-restart-item" : game != null && game.run(p) != null ? "race-menu-item-wheel" : "race-menu-item"));
            it.setItemMeta(meta);
            p.getInventory().setItem(i, it);
        }
    }

    private boolean isRestartItem(ItemStack it) {
        if (it == null || !it.hasItemMeta()) return false;
        Byte b = it.getItemMeta().getPersistentDataContainer().get(menuKey, PersistentDataType.BYTE);
        return b != null && b == 2;
    }

    private boolean isMenuItem(ItemStack it) {
        return it != null && it.hasItemMeta() && it.getItemMeta().getPersistentDataContainer().has(menuKey, PersistentDataType.BYTE);
    }

    private int slotOfMenuItem(Player p) {
        for (int i = 0; i < 9; i++) if (isMenuItem(p.getInventory().getItem(i))) return i;
        return -1;
    }

    /** The race menu's holder: a chest-style screen nothing can be taken from. */
    static final class Menu implements InventoryHolder {
        Inventory inv;

        @Override
        public Inventory getInventory() {
            return inv;
        }
    }

    /** Opens the race menu (the track list; modes and cars follow in later milestones). */
    void openMenu(Player p) {
        if (menus != null) {
            menus.lobby(p);
            plugin.testHooks().log("SMPRACE", Map.of("event", "menu", "player", p.getName()));
            return;
        }
        Menu m = new Menu();
        Component title = plugin.messenger().render("race-menu-title", Messenger.Channel.ACTIONBAR);
        m.inv = Bukkit.createInventory(m, 27, title == null ? Component.text("race menu") : title);
        ItemStack none = new ItemStack(Material.BARRIER);
        ItemMeta meta = none.getItemMeta();
        Component nn = plugin.messenger().render("race-menu-no-tracks", Messenger.Channel.ACTIONBAR);
        meta.displayName((nn == null ? Component.text("no tracks yet") : nn).decoration(TextDecoration.ITALIC, false));
        none.setItemMeta(meta);
        m.inv.setItem(13, none);
        p.openInventory(m.inv);
        menuHints(p);
        plugin.testHooks().log("SMPRACE", Map.of("event", "menu", "player", p.getName()));
    }

    @EventHandler(priority = EventPriority.HIGH)
    void onUse(PlayerInteractEvent e) {
        if (!active() || e.getHand() != EquipmentSlot.HAND) return;
        if (isMenuItem(e.getItem()) && (e.getAction() == Action.RIGHT_CLICK_AIR || e.getAction() == Action.RIGHT_CLICK_BLOCK)) {
            e.setCancelled(true);
            if (isRestartItem(e.getItem())) {
                RaceRun r = game == null ? null : game.run(e.getPlayer());
                if (r != null && r.mode == RaceRun.Mode.TRIAL) game.restart(r, !r.track.circuit());
                plugin.testHooks().log("SMPRACE", Map.of("event", "restart-item", "player", e.getPlayer().getName()));
                return;
            }
            openMenu(e.getPlayer());
            return;
        }
        if (e.getAction() == Action.RIGHT_CLICK_BLOCK && !exempt(e.getPlayer())) e.setCancelled(true);   // nothing to use here
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    void onClick(InventoryClickEvent e) {
        if (!active()) return;
        if (e.getInventory().getHolder() instanceof Menu) {
            e.setCancelled(true);
            return;
        }
        if (e.getInventory().getHolder() instanceof RaceMenus.Chest c) {
            e.setCancelled(true);
            // a right click only points (phones: a long-press is a right click and shows the item's name); a tap acts
            if (e.getClick().isRightClick()) return;
            if (e.getWhoClicked() instanceof Player p && e.getClickedInventory() == e.getInventory() && menus != null) {
                int slot = e.getSlot();
                Bukkit.getScheduler().runTask(plugin, () -> menus.clicked(p, c, slot));
            }
            return;
        }
        if (isMenuItem(e.getCurrentItem()) || isMenuItem(e.getCursor())) e.setCancelled(true);   // the menu item stays put
        if (e.getClick() == org.bukkit.event.inventory.ClickType.NUMBER_KEY && e.getWhoClicked() instanceof Player p
                && isMenuItem(p.getInventory().getItem(e.getHotbarButton()))) e.setCancelled(true);
    }

    @EventHandler
    void onClose(org.bukkit.event.inventory.InventoryCloseEvent e) {
        if (active() && menus != null && e.getInventory().getHolder() instanceof RaceMenus.Chest c && e.getPlayer() instanceof Player p)
            menus.closed(p, c);
    }

    /** The sneak key's presses, for "sneak again to retire" (RaceCars.mayLeave counts presses, not dismount attempts). */
    @EventHandler
    void onInput(org.bukkit.event.player.PlayerInputEvent e) {
        if (active() && cars != null) cars.input(e.getPlayer(), e.getInput().isSneak());
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    void onDrag(InventoryDragEvent e) {
        if (active() && (e.getInventory().getHolder() instanceof Menu
                || e.getInventory().getHolder() instanceof RaceMenus.Chest)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onOpen(InventoryOpenEvent e) {
        if (!active() || e.getInventory().getHolder() instanceof Menu || e.getInventory().getHolder() instanceof RaceMenus.Chest) return;
        InventoryType t = e.getInventory().getType();
        if (t != InventoryType.PLAYER && t != InventoryType.CRAFTING && e.getPlayer() instanceof Player p && !exempt(p))
            e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onSwap(PlayerSwapHandItemsEvent e) {
        if (active() && (isMenuItem(e.getMainHandItem()) || isMenuItem(e.getOffHandItem()))) e.setCancelled(true);
    }

    // ------------------------------------------------------------------ join, leave, the void

    @EventHandler(priority = EventPriority.MONITOR)
    void onJoin(PlayerJoinEvent e) {
        if (!active()) return;
        Player p = e.getPlayer();
        toLobby(p);
        // the whole welcome once per player, ever; every later join a single line (the deathmatch's rule, owner 12-22)
        plugin.messenger().send(p, plugin.hints().firstTime(p, "race-welcome") ? "race-welcome" : "race-welcome-short", Messenger.Channel.CHAT);
    }

    /** Nothing is crafted here: no "new recipe" pop-up, which lay on the boss bar's right half. */
    @EventHandler(ignoreCancelled = true)
    void onRecipe(org.bukkit.event.player.PlayerRecipeDiscoverEvent e) {
        if (active()) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onQuit(PlayerQuitEvent e) {
        if (!active()) return;
        if (game != null) game.quit(e.getPlayer());
        if (cars != null) cars.forget(e.getPlayer());
        if (menus != null) menus.quit(e.getPlayer());
        lastNag.remove(e.getPlayer().getUniqueId());
        pickedTrack.remove(e.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    void onRespawn(PlayerRespawnEvent e) {
        if (!active()) return;
        e.setRespawnLocation(lobby());
        Player p = e.getPlayer();
        Bukkit.getScheduler().runTask(plugin, () -> { if (p.isOnline()) toLobby(p); });
    }

    /** On foot below the lobby (walked off a ledge, an op's teleport gone wrong): back to the lobby, never a void death. */
    @EventHandler(ignoreCancelled = true)
    void onMove(PlayerMoveEvent e) {
        if (!active() || !e.hasChangedPosition() || e.getPlayer().isInsideVehicle()) return;
        if (!Lobby.fell(e.getTo().getY() - LOBBY_Y)) return;
        Player p = e.getPlayer();
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!p.isOnline()) return;
            p.setFallDistance(0);
            p.teleport(lobby());
            long now = plugin.clock().millis();
            Long last = lastNag.get(p.getUniqueId());
            if (last == null || now - last > 3000) plugin.messenger().send(p, "race-fell", Messenger.Channel.ACTIONBAR);
            lastNag.put(p.getUniqueId(), now);
        });
    }

    // ------------------------------------------------------------------ house rules

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onHurt(EntityDamageEvent e) {
        if (active() && e.getEntity() instanceof Player) e.setCancelled(true);   // nobody on foot gets hurt here
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onDrop(PlayerDropItemEvent e) {
        if (active() && !exempt(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onPickup(EntityPickupItemEvent e) {
        if (active() && e.getEntity() instanceof Player p && !exempt(p)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onFood(FoodLevelChangeEvent e) {
        if (active()) e.setCancelled(true);
    }

    /** SMP-only commands answer with a line instead of "unknown command" (they exist in the jar, just not here). */
    private static final Set<String> SMP_ONLY = Set.of("flair", "stats", "warp", "vault", "trade", "image", "go", "kit", "spawn");

    @EventHandler(priority = EventPriority.HIGHEST)
    void onCommandTree(PlayerCommandSendEvent e) {
        if (active() && !e.getPlayer().hasPermission("smppolish.admin"))
            e.getCommands().removeIf(c -> !CommandNames.sideServerShows(c, Set.of()));
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    void onCommand(PlayerCommandPreprocessEvent e) {
        if (!active() || e.getPlayer().hasPermission("smppolish.admin")) return;
        if (SMP_ONLY.contains(CommandNames.base(e.getMessage()))) {
            e.setCancelled(true);
            plugin.messenger().send(e.getPlayer(), "race-not-here", Messenger.Channel.CHAT);
        }
    }

    /** /race lobby [player] (ops; invisible to players: the node needs smppolish.admin and race mode). */
    LiteralCommandNode<CommandSourceStack> adminNode() {
        return Commands.literal("race")
                .requires(s -> active() && s.getSender().hasPermission("smppolish.admin"))
                .then(Commands.literal("lobby")
                        .executes(c -> {
                            if (!(c.getSource().getExecutor() instanceof Player p)) return 0;
                            toLobby(p);
                            return 1;
                        })
                        .then(Commands.argument("player", StringArgumentType.word()).executes(c -> {
                            Player p = Bukkit.getPlayerExact(StringArgumentType.getString(c, "player"));
                            if (p == null) {
                                c.getSource().getSender().sendMessage(Component.text("not online", NamedTextColor.GRAY));
                                return 0;
                            }
                            toLobby(p);
                            return 1;
                        })))
                .build();
    }
}
