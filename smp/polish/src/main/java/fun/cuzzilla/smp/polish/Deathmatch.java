package fun.cuzzilla.smp.polish;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.tree.LiteralCommandNode;
import fun.cuzzilla.smp.polish.core.DeathmatchRules;
import fun.cuzzilla.smp.polish.core.DeathmatchRules.Point;
import fun.cuzzilla.smp.polish.core.Streaks;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.GameRules;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Directional;
import org.bukkit.block.BlockFace;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerInputEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.player.PlayerToggleFlightEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerCommandSendEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scoreboard.DisplaySlot;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Scoreboard;

/**
 * FPS deathmatch (owner 2026-12-14, docs/GUNS-PLAN.md § Deathmatch server): the guns test range, on its OWN small
 * server (compose service "fps", Server Links → /fps/). Free-for-all: pick a loadout (any gun + a sidearm), spawn as
 * far from everyone as the map allows, two seconds of spawn protection (gone when you fire), CoD-style health
 * (nothing for 4 s after a hit, then it comes back fast), a kill feed, streak callouts, rounds of 10 minutes or first
 * to 30. Nothing is saved: the world is never written, the arena is rebuilt on start when no map is installed.
 *
 * The respawn screen (owner 2026-12-21, "pick before spawning", against spawn-trapping): after a death, on joining and
 * between rounds you WAIT: hidden from everyone, can't be hit, can't shoot or touch anything, frozen where you died (you
 * see only what you saw then: no overview, no flying through walls), with the loadout menu open. You appear on the map
 * only when you click Deploy (or by yourself after fps.deploy-seconds); the spawn is picked at that moment, far from
 * everyone on the map, then the usual spawn protection. Not spectator mode: the server ignores a spectator's clicks in
 * a menu.
 *
 * Active only with {@code fps.server: true} (fps/polish.yml). Numbers live in Guns (config `guns:`), tuned live
 * with /gun.
 */
final class Deathmatch implements Listener {
    static final String ARENA_FILE = "fps-arena.txt", SPAWNS_FILE = "fps-spawns.txt";   // the fps server only
    private static final int FLOOR_Y = 64;

    private final SmpPolish plugin;
    private final NamespacedKey menuKey;
    private final Map<UUID, String> primary = new HashMap<>(), secondary = new HashMap<>();
    /** Attachments picked per player per gun ("type=id;..."), put on every spawn's guns. */
    private final Map<UUID, Map<String, String>> attach = new java.util.HashMap<>();
    private final Map<UUID, Long> protectedUntil = new HashMap<>(), lastHurt = new HashMap<>(), spawnedAt = new HashMap<>();
    private final Map<String, Integer> roundKills = new LinkedHashMap<>(), roundDeaths = new LinkedHashMap<>();
    private Streaks streaks;
    private List<Point> spawns = new ArrayList<>();
    private Location centre;
    private long roundStart;
    private int rotate;
    private boolean dirty;
    /** The end of a round (owner 2026-12-20): until then nobody has a gun, nothing hurts, the result is on screen. */
    private long restUntil;
    private List<String> lastRank = List.of();
    /** Died with a loadout screen open: what puts the same page back after the respawn. */
    private final Map<UUID, java.util.function.Consumer<Player>> reopen = new HashMap<>();
    /** Waiting to deploy: the time they deploy by themselves. Hidden, frozen, the loadout menu open. */
    private final Map<UUID, Long> waiting = new HashMap<>();
    /** No clock on the pick screen: joining (until the world shows) or held for being idle (see present). */
    private static final long NO_CLOCK = Long.MAX_VALUE;
    private final Map<UUID, Long> lastInput = new HashMap<>(), waitStart = new HashMap<>();
    /** Where a death leaves its camera (the respawn puts them there). */
    private final Map<UUID, Location> camera = new HashMap<>();
    /** The DEPLOY row: six green slots across the bottom (the attachment buttons keep 45/46). Wide so nobody misses it,
     *  and still there where Minecraft's first-visit tutorial toast covers the right edge. */
    private static final int DEPLOY_FROM = 48, DEPLOY_TO = 53;
    /** Joined and still loading the world: the menu opens once the client shows it (a screen sent earlier can be lost). */
    private final Set<UUID> menuOnLoad = new java.util.HashSet<>(), loadedEarly = new java.util.HashSet<>();

    Deathmatch(SmpPolish plugin) {
        this.plugin = plugin;
        this.menuKey = new NamespacedKey(plugin, "loadout-menu");
        if (!active()) return;
        streaks = new Streaks(List.of(3, 5, 10, 15, 20), 5, Integer.MAX_VALUE, 10_000L);
        Bukkit.getScheduler().runTask(plugin, () -> {
            World w = Bukkit.getWorlds().get(0);
            setUp(w);
            plugin.getLogger().info("fps: " + (new File(plugin.getDataFolder(), ARENA_FILE).isFile() ? "installed map"
                    : "placeholder arena") + ", " + spawns.size() + " spawns");
            roundStart = plugin.clock().millis();
            for (Player p : Bukkit.getOnlinePlayers()) enterWaiting(p, fallbackCamera(), this::openMenu);
        });
        Guns guns = plugin.guns();
        guns.mayShoot = p -> {
            if (resting() || isWaiting(p)) return false;
            protectedUntil.remove(p.getUniqueId());   // firing ends your own spawn protection
            return true;
        };
        guns.mayHit = (a, v) -> !resting() && !(v instanceof Player vp && (isProtected(vp) || isWaiting(vp)));
        guns.offMap = this::isWaiting;
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 10, 10);
        plugin.testHooks().state("fps", a -> {
            Map<String, Object> players = new LinkedHashMap<>();
            for (Player p : Bukkit.getOnlinePlayers()) {
                Streaks.Record r = streaks.get(p.getUniqueId());
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("kills", roundKills.getOrDefault(p.getName(), 0));
                m.put("deaths", roundDeaths.getOrDefault(p.getName(), 0));
                m.put("streak", r.streak);
                m.put("protected", isProtected(p));
                m.put("protectedMs", Math.max(0, protectedUntil.getOrDefault(p.getUniqueId(), 0L) - plugin.clock().millis()));
                m.put("primary", primary.getOrDefault(p.getUniqueId(), ""));
                m.put("secondary", secondary.getOrDefault(p.getUniqueId(), ""));
                m.put("health", p.getHealth());
                m.put("waiting", isWaiting(p));
                m.put("deployS", isWaiting(p) ? Math.min(deploySeconds(), DeathmatchRules.deployLeft(waiting.get(p.getUniqueId()), plugin.clock().millis())) : -1);
                m.put("held", held(p));
                m.put("seenBy", Bukkit.getOnlinePlayers().stream().filter(o -> !o.equals(p) && o.canSee(p)).map(Player::getName).toList());
                m.put("flying", p.isFlying());
                players.put(p.getName(), m);
            }
            return Map.of("spawns", spawns.size(), "players", players, "roundMs", plugin.clock().millis() - roundStart, "resting", resting());
        });
    }

    boolean active() {
        return plugin.settings().on("fps.server");
    }

    private ConfigurationSection cfg() {
        return plugin.settings().merged().getConfigurationSection("fps");
    }

    // ------------------------------------------------------------------ the world

    private void setUp(World w) {
        w.setAutoSave(false);
        w.setGameRule(GameRules.ADVANCE_TIME, false);
        w.setGameRule(GameRules.ADVANCE_WEATHER, false);
        w.setGameRule(GameRules.SPAWN_MOBS, false);
        w.setGameRule(GameRules.MOB_GRIEFING, false);
        w.setGameRule(GameRules.RANDOM_TICK_SPEED, 0);
        w.setGameRule(GameRules.IMMEDIATE_RESPAWN, true);
        w.setGameRule(GameRules.KEEP_INVENTORY, false);
        w.setGameRule(GameRules.NATURAL_HEALTH_REGENERATION, false);   // ours: CoD-style (tick)
        w.setGameRule(GameRules.SHOW_ADVANCEMENT_MESSAGES, false);
        w.setGameRule(GameRules.SHOW_DEATH_MESSAGES, false);           // ours: the kill feed
        w.setTime(cfg().getLong("time", 6000));
        w.setStorm(false);
        centre = new Location(w, 0.5, FLOOR_Y, 0.5);
        File arena = new File(plugin.getDataFolder(), ARENA_FILE);
        if (arena.isFile()) {
            spawns = installedSpawns();
        } else {
            for (DeathmatchRules.Block b : DeathmatchRules.placeholder()) {
                Material m = Material.matchMaterial(b.type());
                if (m == null) continue;
                var block = w.getBlockAt(b.x(), FLOOR_Y + b.y(), b.z());
                BlockData data = m.createBlockData();
                if (data instanceof Directional d && m == Material.LADDER) d.setFacing(BlockFace.NORTH);
                block.setBlockData(data, false);
            }
            spawns = new ArrayList<>();
            for (Point p : DeathmatchRules.placeholderSpawns()) spawns.add(new Point(p.x(), FLOOR_Y + p.y(), p.z()));
            w.getWorldBorder().setCenter(0.5, 0.5);
            w.getWorldBorder().setSize(70);
        }
        w.setSpawnLocation(centre);
    }

    /** An installed map lists its spawns in fps-spawns.txt ("x y z" per line, set with /fps spawn add). */
    private List<Point> installedSpawns() {
        List<Point> out = new ArrayList<>();
        File f = new File(plugin.getDataFolder(), SPAWNS_FILE);
        try {
            if (f.isFile()) for (String line : java.nio.file.Files.readAllLines(f.toPath())) {
                String[] p = line.trim().split("\\s+");
                if (p.length >= 3) out.add(new Point(Double.parseDouble(p[0]), Double.parseDouble(p[1]), Double.parseDouble(p[2])));
            }
        } catch (Exception e) {
            plugin.getLogger().warning("fps-spawns.txt: " + e);
        }
        if (out.isEmpty()) out.add(new Point(0.5, FLOOR_Y, 0.5));
        return out;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onUnload(ChunkUnloadEvent e) {
        if (active()) e.setSaveChunk(false);
    }

    // ------------------------------------------------------------------ spawning + loadouts

    private boolean isProtected(Player p) {
        Long until = protectedUntil.get(p.getUniqueId());
        return until != null && until > plugin.clock().millis();
    }

    private boolean resting() {
        return restUntil != 0;
    }

    void spawn(Player p) {
        if (p.isDead()) {
            // never heal a dead player: the server would then ignore their respawn and they could not die again
            // (a round ending on a kill left its victim invincible until they rejoined). onRespawn comes back here.
            p.spigot().respawn();
            return;
        }
        List<Point> enemies = new ArrayList<>();
        for (Player o : Bukkit.getOnlinePlayers()) {
            if (!o.equals(p) && !o.isDead() && !isWaiting(o)) enemies.add(new Point(o.getX(), o.getY(), o.getZ()));
        }
        Point s = DeathmatchRules.pickSpawn(spawns, enemies, rotate++);
        Location at = new Location(centre.getWorld(), s.x(), s.y(), s.z());
        at.setDirection(centre.toVector().subtract(at.toVector()).setY(0));   // face the middle
        p.teleport(at);
        p.setGameMode(GameMode.ADVENTURE);
        p.setHealth(p.getAttribute(Attribute.MAX_HEALTH).getValue());
        p.setFoodLevel(20);
        p.setSaturation(0);
        p.setFireTicks(0);
        loadout(p);
        protectedUntil.put(p.getUniqueId(), plugin.clock().millis() + cfg().getLong("spawn-protection-ms", 2000));
        spawnedAt.put(p.getUniqueId(), plugin.clock().millis());
        sidebar(p);
    }

    // ------------------------------------------------------------------ the respawn screen

    boolean isWaiting(Player p) {
        return waiting.containsKey(p.getUniqueId());
    }

    private long deploySeconds() {
        return Math.max(1, cfg().getLong("deploy-seconds", 10));
    }

    /** On the pick screen with no clock running because they haven't touched anything (not: still loading in). */
    private boolean held(Player p) {
        Long d = waiting.get(p.getUniqueId());
        return d != null && d == NO_CLOCK && !menuOnLoad.contains(p.getUniqueId());
    }

    private boolean present(Player p, long now) {
        UUID id = p.getUniqueId();
        return DeathmatchRules.present(lastInput.get(id), waitStart.getOrDefault(id, now), now,
                Math.max(0, cfg().getLong("idle-seconds", 30)) * 1000L);
    }

    /** The deadline for a wait starting now: the deploy clock for someone who is there, none for an idle player. */
    private long clockFor(Player p, long now) {
        return present(p, now) ? now + deploySeconds() * 1000L : NO_CLOCK;
    }

    /**
     * The player did something (a key, a click, a look around). Held on the pick screen for being idle, their clock
     * starts now, the full deploy time, like a fresh wait.
     */
    private void touched(Player p) {
        if (!active()) return;
        UUID id = p.getUniqueId();
        long now = plugin.clock().millis();
        lastInput.put(id, now);
        if (held(p)) {
            waiting.put(id, now + deploySeconds() * 1000L);
            plugin.testHooks().log("SMPFPS", Map.of("event", "clock", "player", p.getName()));
        }
    }

    /** Somewhere to wait when there's no death to stay at (joining, a fall out of the map): a spawn point, facing in. */
    private Location fallbackCamera() {
        Point s = spawns.get(Math.floorMod(rotate++, spawns.size()));
        Location at = new Location(centre.getWorld(), s.x(), s.y(), s.z());
        at.setDirection(centre.toVector().subtract(at.toVector()).setY(0));
        return at;
    }

    /** Hidden, frozen at `cam`, nothing in hand but the loadout compass; `page` (the menu, or the page they died on) opens. */
    private final java.util.Set<UUID> welcomed = new java.util.HashSet<>();   // got the welcome this tick: no deploy hint on top

    private void enterWaiting(Player p, Location cam, java.util.function.Consumer<Player> page) {
        UUID id = p.getUniqueId();
        long now = plugin.clock().millis();
        waitStart.put(id, now);
        waiting.put(id, clockFor(p, now));
        protectedUntil.remove(id);
        if (cam != null && (cam.getWorld() != p.getWorld() || cam.distanceSquared(p.getLocation()) > 0.01)) p.teleport(cam);
        p.setGameMode(GameMode.ADVENTURE);
        p.setHealth(p.getAttribute(Attribute.MAX_HEALTH).getValue());
        p.setFoodLevel(20);
        p.setFireTicks(0);
        p.getInventory().clear();
        p.getInventory().setItem(8, menuItem());
        p.getInventory().setHeldItemSlot(8);
        p.setAllowFlight(true);                                       // hovering: no falling, no walking, no jumping
        p.setFlying(true);
        p.setFlySpeed(0f);
        p.setWalkSpeed(0f);
        for (Player o : Bukkit.getOnlinePlayers()) if (!o.equals(p)) o.hidePlayer(plugin, p);
        sidebar(p);
        if (page != null) page.accept(p);
        // not on top of the welcome, which says the same thing two lines above it (walkthrough 2026-12-22: 8 chat lines
        // at once on a first join): the hint is for the first time they wait without having just read the welcome
        if (!welcomed.remove(p.getUniqueId()))
            plugin.hints().offerChat(p, "fps-deploy", "hint-fps-deploy", Placeholder.unparsed("s", Long.toString(deploySeconds())));
        plugin.testHooks().log("SMPFPS", Map.of("event", "waiting", "player", p.getName()));
    }

    private static void free(Player p) {
        p.setFlying(false);
        p.setAllowFlight(false);
        p.setFlySpeed(0.1f);
        p.setWalkSpeed(0.2f);
    }

    /** Onto the map: the spawn is picked now, far from everyone who's on it. */
    void deploy(Player p) {
        if (waiting.remove(p.getUniqueId()) == null) return;
        p.closeInventory();
        free(p);
        for (Player o : Bukkit.getOnlinePlayers()) if (!o.equals(p)) o.showPlayer(plugin, p);
        spawn(p);
        plugin.testHooks().log("SMPFPS", Map.of("event", "deploy", "player", p.getName()));
    }

    /** The Deploy button: counts down (its number is the seconds left); grey while a round's result shows. */
    private void deployRow(Inventory inv, Player p, long now) {
        ItemStack b = deployButton(p, now);
        for (int i = DEPLOY_FROM; i <= DEPLOY_TO; i++) inv.setItem(i, b);
    }

    private static boolean isDeploySlot(int raw) { return raw >= DEPLOY_FROM && raw <= DEPLOY_TO; }

    private ItemStack deployButton(Player p, long now) {
        boolean rest = resting(), held = !rest && held(p);
        long left = rest ? Math.max(1, (restUntil - now + 999) / 1000)
                : held ? 1 : Math.min(deploySeconds(), DeathmatchRules.deployLeft(waiting.getOrDefault(p.getUniqueId(), now), now));
        ItemStack it = new ItemStack(rest ? Material.GRAY_CONCRETE : Material.LIME_CONCRETE, (int) Math.max(1, Math.min(64, left)));
        String a = primary.getOrDefault(p.getUniqueId(), cfg().getString("default-primary", "m4a1"));
        String b = secondary.getOrDefault(p.getUniqueId(), cfg().getString("default-secondary", "glock_17"));
        Component name = plugin.messenger().render(rest ? "fps-deploy-rest" : held ? "fps-deploy-name-held" : "fps-deploy-name",
                Messenger.Channel.ACTIONBAR, Placeholder.unparsed("s", Long.toString(left)));
        Component lore = plugin.messenger().render(rest ? "fps-deploy-lore-rest" : held ? "fps-deploy-lore-held" : "fps-deploy-lore",
                Messenger.Channel.ACTIONBAR,
                Placeholder.unparsed("primary", plugin.guns().name(a)), Placeholder.unparsed("sidearm", plugin.guns().name(b)),
                Placeholder.unparsed("s", Long.toString(left)));
        it.editMeta(m -> {
            m.itemName(name != null ? name : Component.text(rest ? "next round in " + left : "deploy", NamedTextColor.GREEN));
            if (lore != null) m.lore(List.of(lore.decoration(TextDecoration.ITALIC, false)));
        });
        return it;
    }

    /** Twice a second for each waiting player: the button's countdown, or (menu closed) how to get it back. */
    private void waitingTick(Player p, long now) {
        boolean menu = p.getOpenInventory().getTopInventory().getHolder() instanceof Menu;
        if (menu) deployRow(((Menu) p.getOpenInventory().getTopInventory().getHolder()).inv, p, now);
        // the action bar too (visible under the menu on tall screens): the countdown and what to click, spelled out
        if (!resting() && (menu || p.getOpenInventory().getType() == InventoryType.CRAFTING) && !plugin.hints().holdsActionBar(p))
            plugin.messenger().send(p, (menu ? "fps-wait-menu" : "fps-wait") + (held(p) ? "-held" : ""), Messenger.Channel.ACTIONBAR,
                    Placeholder.unparsed("s", Long.toString(Math.min(deploySeconds(), DeathmatchRules.deployLeft(waiting.get(p.getUniqueId()), now)))));
    }

    /** Waiting with no screen open and a key pressed: the loadout menu comes back (a closed menu never strands anyone). */
    private void nudge(Player p) {
        if (!isWaiting(p) || p.getOpenInventory().getType() != InventoryType.CRAFTING) return;
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (p.isOnline() && isWaiting(p) && p.getOpenInventory().getType() == InventoryType.CRAFTING) openMenu(p);
        });
    }

    @EventHandler(priority = EventPriority.HIGH)
    void onInput(PlayerInputEvent e) {
        var i = e.getInput();
        touched(e.getPlayer());
        if (active() && isWaiting(e.getPlayer())) plugin.testHooks().log("SMPFPS", Map.of("event", "input", "player", e.getPlayer().getName(),
                "input", i.toString(), "open", e.getPlayer().getOpenInventory().getType().name()));
        if (active() && (i.isForward() || i.isBackward() || i.isLeft() || i.isRight() || i.isJump() || i.isSneak() || i.isSprint()))
            nudge(e.getPlayer());
    }

    /** Closing a screen (Escape, the inventory key) is a key press too. */
    @EventHandler(priority = EventPriority.MONITOR)
    void onCloseScreen(org.bukkit.event.inventory.InventoryCloseEvent e) {
        if (e.getReason() == org.bukkit.event.inventory.InventoryCloseEvent.Reason.PLAYER && e.getPlayer() instanceof Player p) touched(p);
    }

    @EventHandler(priority = EventPriority.HIGH)
    void onHeld(PlayerItemHeldEvent e) {
        touched(e.getPlayer());
        if (!active() || !isWaiting(e.getPlayer())) return;
        e.setCancelled(true);
        nudge(e.getPlayer());
    }

    @EventHandler(priority = EventPriority.HIGH)
    void onSwap(PlayerSwapHandItemsEvent e) {
        touched(e.getPlayer());
        if (!active() || !isWaiting(e.getPlayer())) return;
        e.setCancelled(true);
        nudge(e.getPlayer());
    }

    @EventHandler(priority = EventPriority.HIGH)
    void onFlight(PlayerToggleFlightEvent e) {
        touched(e.getPlayer());
        if (!active() || !isWaiting(e.getPlayer())) return;
        e.setCancelled(true);                                         // double-tapping jump doesn't drop them
        nudge(e.getPlayer());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onMove(PlayerMoveEvent e) {
        // turning the head is the player (a push or a fall is not)
        if (e.getFrom().getYaw() != e.getTo().getYaw() || e.getFrom().getPitch() != e.getTo().getPitch()) touched(e.getPlayer());
        if (!active() || !isWaiting(e.getPlayer()) || !e.hasChangedPosition()) return;
        Location keep = e.getFrom().clone();                          // looking around is fine, moving isn't
        keep.setYaw(e.getTo().getYaw());
        keep.setPitch(e.getTo().getPitch());
        e.setTo(keep);
    }

    private void loadout(Player p) {
        p.getInventory().clear();
        p.getInventory().setItem(8, menuItem());
        if (resting()) {                                              // no guns at the end of a round, just the loadout
            p.getInventory().setHeldItemSlot(8);
            return;
        }
        Guns guns = plugin.guns();
        String a = primary.getOrDefault(p.getUniqueId(), cfg().getString("default-primary", "m4a1"));
        String b = secondary.getOrDefault(p.getUniqueId(), cfg().getString("default-secondary", "glock_17"));
        ItemStack one = guns.item(a), two = guns.item(b);
        Map<String, String> mine = attach.getOrDefault(p.getUniqueId(), Map.of());
        if (one != null) guns.setAttachments(one, mine.getOrDefault(a, ""));
        if (two != null) guns.setAttachments(two, mine.getOrDefault(b, ""));
        if (one != null) p.getInventory().setItem(0, one);
        if (two != null) p.getInventory().setItem(1, two);
        for (String g : cfg().getStringList("grenades")) {            // one of each per life (fps.grenades)
            ItemStack it = plugin.grenades().item(g, 1);
            if (it != null) p.getInventory().addItem(it);
        }
        p.getInventory().setHeldItemSlot(0);
    }

    private ItemStack menuItem() {
        ItemStack it = new ItemStack(Material.COMPASS);
        it.editMeta(m -> {
            m.itemName(Component.text("Loadout", NamedTextColor.WHITE));
            m.lore(List.of(Component.text("right-click: pick your guns", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false)));
            m.getPersistentDataContainer().set(menuKey, PersistentDataType.BYTE, (byte) 1);
        });
        return it;
    }

    private static final class Menu implements InventoryHolder {
        Inventory inv;

        @Override
        public Inventory getInventory() {
            return inv;
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    void onUse(PlayerInteractEvent e) {
        if (!active()) return;
        touched(e.getPlayer());
        if (isWaiting(e.getPlayer())) {                               // waiting touches nothing; any click brings the menu
            e.setCancelled(true);
            nudge(e.getPlayer());
            return;
        }
        ItemStack it = e.getItem();
        if (it != null && it.getType() == Material.COMPASS && it.hasItemMeta()
                && it.getItemMeta().getPersistentDataContainer().has(menuKey)) {
            e.setCancelled(true);
            openMenu(e.getPlayer());
        }
    }

    void openMenu(Player p) {
        Menu h = new Menu();
        h.inv = Bukkit.createInventory(h, 54, Component.text(isWaiting(p) ? "Pick a gun, then click DEPLOY ▼" : "Loadout · click a gun"));
        fill(p, h);
        p.openInventory(h.inv);
    }

    /** The guns (your two picks shine and say so), the attachment buttons, and while waiting the Deploy button. */
    private void fill(Player p, Menu h) {
        h.inv.clear();
        String a = primary.getOrDefault(p.getUniqueId(), cfg().getString("default-primary", "m4a1"));
        String b = secondary.getOrDefault(p.getUniqueId(), cfg().getString("default-secondary", "glock_17"));
        int i = 0;
        for (String id : plugin.guns().specs().keySet()) {
            if (i >= 45) break;
            ItemStack it = plugin.guns().item(id);
            if (it != null && (id.equals(a) || id.equals(b))) {
                String which = id.equals(a) ? "your primary" : "your sidearm";
                it.editMeta(m -> {
                    m.setEnchantmentGlintOverride(true);
                    List<Component> lore = new ArrayList<>(m.hasLore() ? m.lore() : List.of());
                    lore.add(0, Component.text("✔ " + which, Brand.GLOW).decoration(TextDecoration.ITALIC, false));
                    m.lore(lore);
                });
            }
            h.inv.setItem(i++, it);
        }
        h.inv.setItem(45, attachButton(a, "primary"));
        h.inv.setItem(46, attachButton(b, "sidearm"));
        if (isWaiting(p)) deployRow(h.inv, p, plugin.clock().millis());
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    void onClick(InventoryClickEvent e) {
        if (!active()) return;
        if (e.getWhoClicked() instanceof Player clicker) touched(clicker);
        if (e.getInventory().getHolder() instanceof Menu) {
            e.setCancelled(true);
            if (!(e.getWhoClicked() instanceof Player p) || e.getClickedInventory() != e.getInventory()) return;
            if (isDeploySlot(e.getRawSlot()) && isWaiting(p)) {
                if (resting()) p.playSound(p.getLocation(), org.bukkit.Sound.BLOCK_NOTE_BLOCK_BASS, 0.6f, 0.8f);
                else deploy(p);
                return;
            }
            if (e.getRawSlot() == 45 || e.getRawSlot() == 46) {
                openAttachments(p, e.getRawSlot() == 45 ? primary.getOrDefault(p.getUniqueId(), cfg().getString("default-primary", "m4a1"))
                        : secondary.getOrDefault(p.getUniqueId(), cfg().getString("default-secondary", "glock_17")));
                return;
            }
            String id = plugin.guns().gunOf(e.getCurrentItem());
            if (id == null) return;
            boolean side = isSidearm(id);
            (side ? secondary : primary).put(p.getUniqueId(), id);
            if (isWaiting(p)) {                                       // choosing before spawning: it's yours when you deploy
                p.playSound(p.getLocation(), org.bukkit.Sound.UI_BUTTON_CLICK, 0.5f, 1.2f);
                fill(p, (Menu) e.getInventory().getHolder());
                return;
            }
            p.closeInventory();
            // like CoD: right after spawning the new loadout is yours at once; later it waits for the next spawn
            boolean now = !resting() && plugin.clock().millis() - spawnedAt.getOrDefault(p.getUniqueId(), 0L) <= cfg().getLong("loadout-swap-ms", 6000);
            plugin.messenger().send(p, now ? "fps-loadout-now" : "fps-loadout", Messenger.Channel.ACTIONBAR,
                    Placeholder.unparsed("gun", plugin.guns().name(id)), Placeholder.unparsed("slot", side ? "sidearm" : "primary"));
            if (now) loadout(p);
            return;
        }
        if (e.getWhoClicked() instanceof Player p && p.getGameMode() != GameMode.CREATIVE) e.setCancelled(true);
    }

    private ItemStack attachButton(String gun, String slot) {
        ItemStack it = AttachMenu.button();
        it.editMeta(m -> {
            m.itemName(Component.text("Attachments: " + plugin.guns().name(gun), NamedTextColor.WHITE));
            m.lore(List.of(Component.text(slot + " · all free here", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false)));
        });
        return it;
    }

    private void openAttachments(Player p, String gun) {
        Map<String, String> mine = attach.computeIfAbsent(p.getUniqueId(), u -> new java.util.HashMap<>());
        plugin.attachMenu().open(p, new AttachMenu.Target(gun, mine.getOrDefault(gun, ""), true, () -> mine.getOrDefault(gun, ""), now -> {
            mine.put(gun, now);
            for (ItemStack it : p.getInventory().getContents())        // the gun they're holding changes right away
                if (gun.equals(plugin.guns().gunOf(it))) plugin.guns().setAttachments(it, now);
        }));
    }

    private boolean isSidearm(String id) {
        Object cls = plugin.guns().raw(id).get("class");
        return "pistol".equals(cls) || "hand".equals(cls);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    void onDrag(InventoryDragEvent e) {
        if (active() && e.getWhoClicked().getGameMode() != GameMode.CREATIVE) e.setCancelled(true);
    }

    // ------------------------------------------------------------------ fighting

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onHurt(EntityDamageEvent e) {
        if (active() && e.getEntity() instanceof Player p) lastHurt.put(p.getUniqueId(), plugin.clock().millis());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onDamage(EntityDamageEvent e) {
        if (!active()) return;
        // a waiting player hurts nobody, except with what they threw or fired while still alive: a frag in the air (or a
        // launcher round) is still theirs when it goes off, and so is the kill (they can't start one while waiting)
        if (e.getDamageSource().getCausingEntity() instanceof Player atk && isWaiting(atk)
                && e.getDamageSource().getDamageType() != org.bukkit.damage.DamageType.PLAYER_EXPLOSION) {
            e.setCancelled(true);
            return;
        }
        if (!(e.getEntity() instanceof Player p)) return;
        if (isWaiting(p)) {                                           // not on the map: nothing reaches them, not even /kill
            e.setCancelled(true);
            return;
        }
        if (resting() && e.getCause() != EntityDamageEvent.DamageCause.KILL && e.getCause() != EntityDamageEvent.DamageCause.VOID) {
            e.setCancelled(true);
            return;
        }
        // spawn protection stops other players only (bullets, hits); /kill, the void and the border still work
        if (isProtected(p) && e.getDamageSource().getCausingEntity() instanceof Player atk && !atk.equals(p)) e.setCancelled(true);
        if (e.getCause() == EntityDamageEvent.DamageCause.FALL) e.setDamage(e.getDamage() * 0.5);   // rooftops are fair game
    }

    @EventHandler(priority = EventPriority.HIGH)
    void onDeath(PlayerDeathEvent e) {
        if (!active()) return;
        e.getDrops().clear();
        e.setDroppedExp(0);
        Player p = e.getPlayer();
        Location d = p.getLocation();
        Location fb = fallbackCamera();
        Point c = DeathmatchRules.camera(new Point(d.getX(), d.getY(), d.getZ()), d.getWorld().getWorldBorder().isInside(d), FLOOR_Y,
                new Point(fb.getX(), fb.getY(), fb.getZ()));
        Location cam = c.x() == fb.getX() && c.z() == fb.getZ() && c.y() == fb.getY() ? fb : new Location(d.getWorld(), c.x(), c.y(), c.z(), d.getYaw(), d.getPitch());
        if (p.getKiller() != null && !p.getKiller().equals(p) && p.getKiller().getWorld() == cam.getWorld()) {
            Location eye = cam.clone().add(0, p.getEyeHeight(), 0);           // look at whoever got you, like CoD
            cam.setDirection(p.getKiller().getEyeLocation().toVector().subtract(eye.toVector()));
        }
        camera.put(p.getUniqueId(), cam);
        InventoryHolder open = p.getOpenInventory().getTopInventory().getHolder();
        if (open instanceof Menu) reopen.put(p.getUniqueId(), this::openMenu);
        else {
            java.util.function.Consumer<Player> page = plugin.attachMenu().reopener(open);
            if (page != null) reopen.put(p.getUniqueId(), page);
        }
        // respawn from the server side: a backgrounded tab or a slow phone never sends its respawn request
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (p.isOnline() && p.isDead()) p.spigot().respawn();
        }, 2);
        if (resting()) return;                                        // the round is over: nothing counts any more
        Player killer = p.getKiller();
        Streaks.Outcome o = streaks.death(p.getUniqueId(), killer == null ? null : killer.getUniqueId(), plugin.clock().millis());
        dirty = true;
        roundDeaths.merge(p.getName(), 1, Integer::sum);
        String held = killer == null ? null : plugin.guns().gunOf(killer.getInventory().getItemInMainHand());
        // a frag's kill is the frag's, whatever its thrower holds by now (a launcher's blast is the launcher's)
        var last = p.getLastDamageCause();
        boolean frag = last != null && last.getDamageSource().getDamageType() == org.bukkit.damage.DamageType.PLAYER_EXPLOSION
                && (held == null || !(plugin.guns().raw(held).get("blast") instanceof Map<?, ?>));
        String gun = frag ? "frag" : held;
        if (killer != null && !killer.equals(p)) {
            roundKills.merge(killer.getName(), 1, Integer::sum);
            streaks.seen(killer.getUniqueId(), killer.getName());
            feed(killer.getName(), frag ? plugin.grenades().name("frag") : gun == null ? "✦" : plugin.guns().name(gun), p.getName());
            plugin.messenger().send(killer, "fps-kill", Messenger.Channel.ACTIONBAR, Placeholder.unparsed("victim", p.getName()),
                    Placeholder.unparsed("n", Integer.toString(o.killerStreak())));
            if (o.announce()) broadcast("fps-streak", Placeholder.unparsed("player", killer.getName()),
                    Placeholder.unparsed("n", Integer.toString(o.killerStreak())));
            sidebar(killer);
        } else {
            feed("", "✝", p.getName());
        }
        streaks.seen(p.getUniqueId(), p.getName());
        plugin.testHooks().log("SMPFPS", Map.of("event", "death", "player", p.getName(), "killer", killer == null ? "" : killer.getName(),
                "gun", gun == null ? "" : gun, "streak", o.killerStreak()));
        String over = DeathmatchRules.roundOver(roundKills, cfg().getInt("kill-limit", 30), roundStart, plugin.clock().millis(),
                cfg().getLong("round-minutes", 10) * 60_000L);
        if (over != null) Bukkit.getScheduler().runTask(plugin, () -> endRound(over));
    }

    /** The kill feed, top right in CoD; here a short chat line everyone sees: killer [gun] victim. */
    private void feed(String killer, String gun, String victim) {
        Component c = Component.text(killer, NamedTextColor.WHITE)
                .append(Component.text(" [" + gun + "] ", NamedTextColor.GRAY))
                .append(Component.text(victim, NamedTextColor.RED));
        for (Player o : Bukkit.getOnlinePlayers()) o.sendMessage(c);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    void onRespawn(PlayerRespawnEvent e) {
        if (!active()) return;
        Player p = e.getPlayer();
        Location cam = camera.remove(p.getUniqueId());
        Location at = cam != null ? cam : fallbackCamera();
        e.setRespawnLocation(at);                                     // straight to the camera: no flash of the old spot
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!p.isOnline()) return;
            java.util.function.Consumer<Player> page = reopen.remove(p.getUniqueId());
            if (page == null && !resting()) page = this::openMenu;
            enterWaiting(p, at, page);
        });
    }

    /** Twice a second: CoD-style health, the round clock. */
    private void tick() {
        long now = plugin.clock().millis();
        for (Player p : Bukkit.getOnlinePlayers()) {
            Long deadline = waiting.get(p.getUniqueId());
            if (deadline == null) continue;
            if (!DeathmatchRules.autoDeploy(deadline, now, resting())) waitingTick(p, now);
            else if (present(p, now)) deploy(p);
            else {                                                    // nobody there: no free kill, they stay out of sight
                waiting.put(p.getUniqueId(), NO_CLOCK);
                plugin.testHooks().log("SMPFPS", Map.of("event", "held", "player", p.getName()));
                waitingTick(p, now);
            }
        }
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.isDead() || isWaiting(p)) continue;
            double max = p.getAttribute(Attribute.MAX_HEALTH).getValue();
            double h = DeathmatchRules.regen(p.getHealth(), max, lastHurt.getOrDefault(p.getUniqueId(), 0L), now,
                    cfg().getLong("regen-delay-ms", 4000), cfg().getDouble("regen-per-second", 6), 0.5);
            if (h != p.getHealth()) p.setHealth(h);
        }
        if (resting()) {
            if (now >= restUntil) startRound();
            else for (Player p : Bukkit.getOnlinePlayers()) result(p, now);
            return;
        }
        String over = DeathmatchRules.roundOver(Map.of(), 0, roundStart, now, cfg().getLong("round-minutes", 10) * 60_000L);
        if (over != null) endRound(over);
        else if ((now / 500) % 10 == 0) for (Player p : Bukkit.getOnlinePlayers()) sidebar(p);
    }

    private void endRound(String why) {
        if (resting()) return;                                        // two last kills in one tick, or /fps round end twice
        if (roundKills.isEmpty() && "time".equals(why)) {
            roundStart = plugin.clock().millis();
            return;
        }
        List<String> rank = DeathmatchRules.ranking(roundKills, roundDeaths);
        broadcast("fps-round-over", Placeholder.unparsed("winner", rank.isEmpty() ? "nobody" : rank.get(0)),
                Placeholder.unparsed("n", Integer.toString(rank.isEmpty() ? 0 : roundKills.get(rank.get(0)))));
        for (int i = 0; i < Math.min(3, rank.size()); i++) {
            String n = rank.get(i);
            Component c = Component.text((i + 1) + ". " + n + "  ", NamedTextColor.WHITE)
                    .append(Component.text(roundKills.get(n) + " kills · " + roundDeaths.getOrDefault(n, 0) + " deaths", NamedTextColor.GRAY));
            for (Player o : Bukkit.getOnlinePlayers()) o.sendMessage(c);
        }
        plugin.testHooks().log("SMPFPS", Map.of("event", "round", "why", why, "ranking", rank));
        lastRank = rank;
        long now = plugin.clock().millis();
        restUntil = now + Math.max(1, cfg().getLong("round-end-seconds", 10)) * 1000L;
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.isDead()) p.spigot().respawn();                     // onRespawn: waiting, like everyone now
            else enterWaiting(p, null, null);                         // out of sight where they stand; a menu stays open
            p.setFireTicks(0);
            p.playSound(p.getLocation(), rank.indexOf(p.getName()) == 0 ? org.bukkit.Sound.UI_TOAST_CHALLENGE_COMPLETE
                    : org.bukkit.Sound.BLOCK_BELL_USE, org.bukkit.SoundCategory.MASTER, 0.8f, 1f);
            result(p, now);
        }
    }

    /** The result on screen (refreshed twice a second): who won, your own place and score, the countdown. */
    private void result(Player p, long now) {
        String me = p.getName();
        int place = lastRank.indexOf(me) + 1;
        long left = Math.max(1, (restUntil - now + 999) / 1000);
        Component title = plugin.messenger().render(place == 1 ? "fps-end-win" : "fps-end-title", Messenger.Channel.ACTIONBAR,
                Placeholder.unparsed("winner", lastRank.isEmpty() ? "nobody" : lastRank.get(0)));
        Component sub = plugin.messenger().render("fps-end-you", Messenger.Channel.ACTIONBAR,
                Placeholder.unparsed("place", place > 0 ? "you: #" + place : "you"),
                Placeholder.unparsed("kills", Integer.toString(roundKills.getOrDefault(me, 0))),
                Placeholder.unparsed("deaths", Integer.toString(roundDeaths.getOrDefault(me, 0))));
        Component next = plugin.messenger().render("fps-end-next", Messenger.Channel.ACTIONBAR,
                Placeholder.unparsed("s", Long.toString(left)));
        if (next != null) p.sendActionBar(next);
        if (title == null || sub == null) return;
        p.showTitle(net.kyori.adventure.title.Title.title(title, sub, net.kyori.adventure.title.Title.Times.times(
                java.time.Duration.ZERO, java.time.Duration.ofMillis(1500), java.time.Duration.ofMillis(300))));
    }

    private void startRound() {
        restUntil = 0;
        roundKills.clear();
        roundDeaths.clear();
        roundStart = plugin.clock().millis();
        plugin.testHooks().log("SMPFPS", Map.of("event", "round-start"));
        for (Player p : Bukkit.getOnlinePlayers()) {
            p.clearTitle();
            streaks.get(p.getUniqueId()).streak = 0;
            if (isWaiting(p) && present(p, roundStart)) deploy(p);    // everyone who is there onto the map at once
            else if (isWaiting(p)) {                                  // an idle player stays out of sight, no clock
                waiting.put(p.getUniqueId(), NO_CLOCK);
                plugin.testHooks().log("SMPFPS", Map.of("event", "held", "player", p.getName()));
            }
            else spawn(p);
        }
    }

    private void broadcast(String key, net.kyori.adventure.text.minimessage.tag.resolver.TagResolver... values) {
        for (Player p : Bukkit.getOnlinePlayers()) plugin.messenger().send(p, key, Messenger.Channel.CHAT, values);
    }

    private void sidebar(Player p) {
        Scoreboard sb = p.getScoreboard();
        if (sb == Bukkit.getScoreboardManager().getMainScoreboard()) {
            sb = Bukkit.getScoreboardManager().getNewScoreboard();
            p.setScoreboard(sb);
        }
        Objective o = sb.getObjective("fps");
        if (o == null) {
            o = sb.registerNewObjective("fps", org.bukkit.scoreboard.Criteria.DUMMY, Component.text("deathmatch", Brand.GLOW));
            o.setDisplaySlot(DisplaySlot.SIDEBAR);
        }
        long left = Math.max(0, cfg().getLong("round-minutes", 10) * 60_000L - (plugin.clock().millis() - roundStart)) / 1000;
        o.getScore("kills").setScore(roundKills.getOrDefault(p.getName(), 0));
        o.getScore("deaths").setScore(roundDeaths.getOrDefault(p.getName(), 0));
        o.getScore("streak").setScore(streaks.get(p.getUniqueId()).streak);
        o.getScore("first to").setScore(cfg().getInt("kill-limit", 30));
        o.getScore("minutes left").setScore((int) ((left + 59) / 60));
    }

    Map<UUID, Streaks.Record> records() {
        return streaks == null ? Map.of() : streaks.all();
    }

    /** The tab list's view of the round (TabLines, main thread): leader = most kills (null: nobody has one yet). */
    record TabState(boolean resting, long leftMs, String leader, int leaderKills) {}

    TabState tabState() {
        long now = plugin.clock().millis();
        if (resting()) return new TabState(true, restUntil - now, null, 0);
        List<String> rank = DeathmatchRules.ranking(roundKills, roundDeaths);
        String leader = rank.isEmpty() || roundKills.getOrDefault(rank.get(0), 0) <= 0 ? null : rank.get(0);
        return new TabState(false, cfg().getLong("round-minutes", 10) * 60_000L - (now - roundStart), leader,
                leader == null ? 0 : roundKills.get(leader));
    }

    int roundKills(String name) {
        return roundKills.getOrDefault(name, 0);
    }

    int roundDeaths(String name) {
        return roundDeaths.getOrDefault(name, 0);
    }

    // ------------------------------------------------------------------ house rules

    @EventHandler(priority = EventPriority.MONITOR)
    void onJoin(PlayerJoinEvent e) {
        if (!active()) return;
        streaks.seen(e.getPlayer().getUniqueId(), e.getPlayer().getName());
        // waiting from this moment (the rest follows next tick): they rejoin with the guns they left with, and for
        // that one tick nothing said "not on the map yet", so a client that fired at once got a shot off
        waiting.put(e.getPlayer().getUniqueId(), Long.MAX_VALUE);
        Bukkit.getScheduler().runTask(plugin, () -> {
            Player j = e.getPlayer();
            if (!j.isOnline()) return;
            for (Player o : Bukkit.getOnlinePlayers()) if (!o.equals(j) && isWaiting(o)) j.hidePlayer(plugin, o);
            // the whole welcome once per player, ever; every later join a single line (owner 12-22: 5 lines each time)
            plugin.messenger().send(j, plugin.hints().firstTime(j, "fps-welcome") ? "fps-welcome" : "fps-welcome-short", Messenger.Channel.CHAT,
                    Placeholder.unparsed("s", Long.toString(deploySeconds())));
            welcomed.add(j.getUniqueId());
            enterWaiting(j, fallbackCamera(), null);                 // the first spawn goes through the menu too ...
            waiting.put(j.getUniqueId(), Long.MAX_VALUE);            // ... and the clock starts once they can see it
            menuOnLoad.add(j.getUniqueId());
            if (loadedEarly.remove(j.getUniqueId())) loaded(j);       // (a fast client got there before this tick)
        });
    }

    /** ... once their client has the world on screen. */
    @EventHandler(priority = EventPriority.MONITOR)
    void onLoaded(io.papermc.paper.event.player.PlayerClientLoadedWorldEvent e) {
        if (!active()) return;
        if (!menuOnLoad.contains(e.getPlayer().getUniqueId())) loadedEarly.add(e.getPlayer().getUniqueId());
        else loaded(e.getPlayer());
    }

    private void loaded(Player p) {
        if (!menuOnLoad.remove(p.getUniqueId()) || !isWaiting(p)) return;
        waiting.put(p.getUniqueId(), clockFor(p, plugin.clock().millis()));   // a fresh join: no clock until they touch something
        if (!resting() && p.getOpenInventory().getType() == InventoryType.CRAFTING) openMenu(p);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onQuit(PlayerQuitEvent e) {
        if (!active()) return;
        UUID id = e.getPlayer().getUniqueId();
        protectedUntil.remove(id);
        lastHurt.remove(id);
        spawnedAt.remove(id);
        reopen.remove(id);
        camera.remove(id);
        menuOnLoad.remove(id);
        loadedEarly.remove(id);
        lastInput.remove(id);                                         // a rejoin starts idle: no clock until they touch
        waitStart.remove(id);
        if (waiting.remove(id) != null) {                             // hidden-by lists outlive a rejoin: undo them
            free(e.getPlayer());
            for (Player o : Bukkit.getOnlinePlayers()) o.showPlayer(plugin, e.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onDrop(PlayerDropItemEvent e) {
        if (!active()) return;
        e.setCancelled(true);
        nudge(e.getPlayer());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onPickup(EntityPickupItemEvent e) {
        if (active()) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onFood(FoodLevelChangeEvent e) {
        if (active()) e.setCancelled(true);
    }

    private static final Set<String> SMP_ONLY = Set.of("flair", "stats", "warp", "vault", "trade", "image", "go", "kit", "spawn");

    @EventHandler(priority = EventPriority.HIGHEST)
    void onCommandTree(PlayerCommandSendEvent e) {
        if (active() && !e.getPlayer().hasPermission("smppolish.admin"))
            e.getCommands().removeIf(c -> !fun.cuzzilla.smp.polish.core.CommandNames.sideServerShows(c, Set.of()));
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    void onCommand(PlayerCommandPreprocessEvent e) {
        if (!active() || e.getPlayer().hasPermission("smppolish.admin")) return;
        if (SMP_ONLY.contains(fun.cuzzilla.smp.polish.core.CommandNames.base(e.getMessage()))) {
            e.setCancelled(true);
            plugin.messenger().send(e.getPlayer(), "fps-not-here", Messenger.Channel.CHAT);
        }
    }

    /** /fps spawn add | round end | deploy &lt;player&gt; (ops). */
    LiteralCommandNode<CommandSourceStack> adminNode() {
        return Commands.literal("fps")
                .requires(s -> active() && s.getSender().hasPermission("smppolish.admin"))
                .then(Commands.literal("spawn").then(Commands.literal("add").executes(c -> {
                    if (!(c.getSource().getExecutor() instanceof Player p)) return 0;
                    Location l = p.getLocation();
                    String line = String.format(java.util.Locale.ROOT, "%.1f %.1f %.1f%n", l.getBlockX() + 0.5, l.getY(), l.getBlockZ() + 0.5);
                    try {
                        java.nio.file.Files.writeString(new File(plugin.getDataFolder(), SPAWNS_FILE).toPath(), line,
                                java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
                    } catch (java.io.IOException ex) {
                        return 0;
                    }
                    spawns = installedSpawns();
                    p.sendMessage(Component.text("spawn added (" + spawns.size() + ")", NamedTextColor.GRAY));
                    return 1;
                })))
                .then(Commands.literal("round").then(Commands.literal("end").executes(c -> {
                    endRound("admin");
                    return 1;
                })))
                .then(Commands.literal("deploy").then(Commands.argument("player", StringArgumentType.word()).executes(c -> {
                    Player p = Bukkit.getPlayerExact(StringArgumentType.getString(c, "player"));
                    if (p == null || !isWaiting(p) || resting()) return 0;
                    deploy(p);
                    return 1;
                })))
                .build();
    }

}
