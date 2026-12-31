package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.brawl.Arenas;
import fun.cuzzilla.smp.polish.core.brawl.Arenas.Arena;
import fun.cuzzilla.smp.polish.core.brawl.Arenas.Point;
import fun.cuzzilla.smp.polish.core.brawl.Book;
import fun.cuzzilla.smp.polish.core.CommandNames;
import fun.cuzzilla.smp.polish.core.brawl.Drops;
import fun.cuzzilla.smp.polish.core.brawl.Effect;
import fun.cuzzilla.smp.polish.core.brawl.Fighter;
import fun.cuzzilla.smp.polish.core.brawl.Match;
import fun.cuzzilla.smp.polish.core.brawl.Match.State;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.GameMode;
import org.bukkit.GameRules;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.Lightable;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockPhysicsEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.hanging.HangingBreakEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

import java.io.File;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * Brawl (docs/BRAWL-PLAN.md): SethBling's "Super Craft Bros: Brawl" of January 2013 as a server of its own (compose
 * service "brawl"), active only with {@code brawl.server: true}. What happens when is decided in {@link Match}; this class
 * tells it what players do and carries out what it says. Fighting: {@link BrawlHits}. What is
 * in the arenas: {@link BrawlArena}. Clothes and items: {@link BrawlGear}. What a player sees and hears: {@link BrawlView}.
 *
 * <p>The map is never written: no auto-save, chunks are dropped unsaved. Nothing in it acts by itself: the original's
 * command blocks and redstone were taken out before it was converted (tools/brawl_world.py).
 */
final class Brawl implements Listener, BrawlHits.Host {
    static final String MARKER = ".smp-arena";
    static final TextColor[] COLOURS = {NamedTextColor.WHITE, NamedTextColor.RED, NamedTextColor.GREEN, TextColor.color(0x8FB4FF), NamedTextColor.YELLOW};
    private final SmpPolish plugin;
    private final Random rnd = new Random();
    private final Map<UUID, Integer> onPlate = new HashMap<>();
    private Match match;
    private BrawlHits hits;
    private World world;
    private boolean installed;
    BrawlGear gear;
    private BrawlArena arena;
    private BrawlView view;
    private final Book book = new Book();

    Brawl(SmpPolish plugin) {
        this.plugin = plugin;
        if (!active()) return;
        load();
        new IdleStop(plugin, "brawl", "SMP_BRAWL_IDLE_MINUTES");
        Bukkit.getScheduler().runTaskTimer(plugin, () -> { if (book.changed()) save(); }, 200, 200);
        match = new Match(Match.Rules.DEFAULT, rnd);
        gear = new BrawlGear(plugin);
        hits = new BrawlHits(plugin, this);
        new BrawlPushing(plugin, hits);
        arena = new BrawlArena(plugin, this, rnd);
        view = new BrawlView(plugin, this);
        Bukkit.getPluginManager().registerEvents(arena, plugin);
        Bukkit.getPluginManager().registerEvents(view, plugin);
        Bukkit.getPluginManager().registerEvents(hits, plugin);
        Bukkit.getScheduler().runTask(plugin, () -> {
            world = Bukkit.getWorlds().get(0);
            installed = new File(world.getWorldFolder(), MARKER).isFile() || new File(Bukkit.getWorldContainer(), world.getName() + "/" + MARKER).isFile();
            setUp(world);
            plugin.getLogger().info("brawl: " + (installed ? "map installed" : "NO MAP (./ops.sh brawl-install <map.zip>)") + ", hits " + (hits.original() ? "1.4.7" : "kitpvp"));
            for (Player p : Bukkit.getOnlinePlayers()) enter(p);
            Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 1, 1);
        });
        plugin.testHooks().state("brawl", a -> state());
    }

    boolean active() {
        return plugin.settings().on("brawl.server");
    }

    /** Lives left of somebody in a round; -1: not in one. */
    int lives(Player p) {
        Match.Seat s = match == null || match.practice() ? null : match.seat(p.getUniqueId());
        return s == null || !(s.state() == State.FIGHT || s.state() == State.DOWN || s.state() == State.PODIUM) ? -1 : s.lives();
    }

    /** What the others may look at; changing anything goes through Match's own methods and {@link #carryOut}. */
    Match match() {
        return match;
    }

    World world() {
        return world;
    }

    BrawlHits hits() {
        return hits;
    }

    Book book() {
        return book;
    }

    // ------------------------------------------------------------------ what everybody has done, kept for good

    static final String STATS_FILE = "brawl-stats.json";
    private final com.google.gson.Gson gson = new com.google.gson.GsonBuilder().setPrettyPrinting().create();

    private void load() {
        File f = new File(plugin.getDataFolder(), STATS_FILE);
        if (!f.isFile()) return;
        try {
            Map<String, Book.Line> m = gson.fromJson(java.nio.file.Files.readString(f.toPath()), new com.google.gson.reflect.TypeToken<Map<String, Book.Line>>() { }.getType());
            if (m != null) m.forEach((id, l) -> book.all().put(UUID.fromString(id), l));
        } catch (java.io.IOException | RuntimeException e) {
            plugin.getLogger().log(java.util.logging.Level.WARNING, "brawl: could not read " + STATS_FILE + " (kept aside)", e);
            if (!f.renameTo(new File(f.getPath() + ".bad-" + System.currentTimeMillis()))) plugin.getLogger().warning("brawl: and could not move it aside");
        }
    }

    private void save() {
        Map<String, Book.Line> m = new LinkedHashMap<>();
        book.all().forEach((id, l) -> m.put(id.toString(), l));
        java.nio.file.Path f = plugin.getDataFolder().toPath().resolve(STATS_FILE), tmp = f.resolveSibling(STATS_FILE + ".tmp");
        try {
            java.nio.file.Files.createDirectories(f.getParent());
            java.nio.file.Files.writeString(tmp, gson.toJson(m));
            java.nio.file.Files.move(tmp, f, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (java.io.IOException e) {
            plugin.getLogger().log(java.util.logging.Level.WARNING, "brawl: could not save " + STATS_FILE, e);
        }
    }

    // ------------------------------------------------------------------ /again, /play, /leave

    static final java.util.Set<String> OWN_COMMANDS = java.util.Set.of("again", "play", "leave");

    com.mojang.brigadier.tree.LiteralCommandNode<io.papermc.paper.command.brigadier.CommandSourceStack> node(String name) {
        return io.papermc.paper.command.brigadier.Commands.literal(name)
                .requires(s -> active() && s.getExecutor() instanceof Player)
                .executes(c -> {
                    UUID id = ((Player) c.getSource().getExecutor()).getUniqueId();
                    if (match == null || match.seat(id) == null) return 0;
                    switch (name) {
                        case "again" -> match.again(id);
                        case "play" -> match.play(id);
                        default -> match.leave(id);
                    }
                    carryOut();
                    return com.mojang.brigadier.Command.SINGLE_SUCCESS;
                }).build();
    }

    /** No permission plugin here: a non-op's list of commands is an allowlist, as on the other side servers. */
    @EventHandler(priority = EventPriority.HIGHEST)
    void onCommandTree(org.bukkit.event.player.PlayerCommandSendEvent e) {
        if (!e.getPlayer().hasPermission("smppolish.admin")) e.getCommands().removeIf(c -> !CommandNames.sideServerShows(c, OWN_COMMANDS));
    }

    private Map<String, Object> state() {
        Map<String, Object> players = new LinkedHashMap<>();
        for (Match.Seat s : match.seats()) {
            Player p = Bukkit.getPlayer(s.id());
            players.put(p == null ? s.id().toString() : p.getName(), Map.of("state", s.state().name(), "colour", s.colour(),
                    "fighter", s.fighter() == null ? "" : s.fighter().id(), "lives", s.lives(), "health", p == null ? 0 : p.getHealth()));
        }
        return new LinkedHashMap<>(Map.of("installed", installed, "phase", match.phase().name(), "arena", match.arena(), "practice", match.practice(),
                "hits", hits.original() ? "1.4.7" : "kitpvp", "players", players));
    }

    // ------------------------------------------------------------------ the world: looks after itself, never written

    private void setUp(World w) {
        w.setAutoSave(false);
        w.setGameRule(GameRules.ADVANCE_TIME, false);
        w.setGameRule(GameRules.ADVANCE_WEATHER, false);
        w.setGameRule(GameRules.SPAWN_MOBS, false);
        w.setGameRule(GameRules.MOB_GRIEFING, false);
        w.setGameRule(GameRules.RANDOM_TICK_SPEED, 0);
        w.setGameRule(GameRules.FIRE_SPREAD_RADIUS_AROUND_PLAYER, 0);
        w.setGameRule(GameRules.IMMEDIATE_RESPAWN, true);
        w.setGameRule(GameRules.RESPAWN_RADIUS, 0);
        w.setGameRule(GameRules.SHOW_ADVANCEMENT_MESSAGES, false);
        w.setDifficulty(org.bukkit.Difficulty.NORMAL);
        w.setTime(6000);
        w.setStorm(false);
        for (Chunk c : w.getLoadedChunks()) clear(c);
        if (!installed) return;
        for (int c = 1; c <= Match.COLOURS; c++) door(c, true);
        for (Arena a : Arenas.ALL) for (int c = 1; c <= Match.COLOURS; c++) lamps(a, c, 0);
    }

    private static void clear(Chunk c) {
        for (Entity e : c.getEntities()) if (e instanceof Mob || e instanceof Item) e.remove();
    }

    @EventHandler
    void onChunkLoad(ChunkLoadEvent e) {
        clear(e.getChunk());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onUnload(ChunkUnloadEvent e) {
        e.setSaveChunk(false);
    }

    void shutdown() {
        if (!active()) return;
        save();
        for (World w : Bukkit.getWorlds()) for (Chunk c : w.getLoadedChunks()) c.unload(false);
    }

    /** Lamps burn without power and doors stand without redstone: nothing here may change by itself. */
    @EventHandler(ignoreCancelled = true)
    void onPhysics(BlockPhysicsEvent e) {
        Material m = e.getBlock().getType();
        if (m == Material.REDSTONE_LAMP || m == Material.WATER || m == Material.LAVA) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    void onExplode(EntityExplodeEvent e) {
        e.blockList().clear();
    }

    @EventHandler(ignoreCancelled = true)
    void onSpawn(CreatureSpawnEvent e) {
        switch (e.getSpawnReason()) {
            case CUSTOM, SLIME_SPLIT, INFECTION -> { }        // ours, a slime's halves, a villager a zombie killed
            default -> e.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    void onHanging(HangingBreakEvent e) {
        e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    void onFrame(PlayerInteractEntityEvent e) {
        if (e.getRightClicked() instanceof org.bukkit.entity.Hanging) e.setCancelled(true);
    }

    Location at(Point p, float yaw) {
        return new Location(world, p.x() + 0.5, p.y(), p.z() + 0.5, yaw, 0);
    }

    /** Closed: the colour's wool stands on its plate. */
    private void door(int colour, boolean open) {
        int z = 3 - (colour - 1) * 2;
        Block in = world.getBlockAt(-7, 65, z), out = world.getBlockAt(-8, 65, z);
        Material wool = out.getType().isAir() ? in.getType() : out.getType();
        if (wool.isAir()) return;
        in.setType(open ? Material.AIR : wool, false);
        out.setType(wool, false);
    }

    private void lamps(Arena a, int colour, int lives) {
        for (int i = 1; i <= 5; i++) {
            Point p = a.lamp(colour, i);
            Block b = world.getBlockAt(p.x(), p.y(), p.z());
            if (b.getBlockData() instanceof Lightable l && l.isLit() != i <= lives) {
                l.setLit(i <= lives);
                b.setBlockData(l, false);
            }
        }
    }

    // ------------------------------------------------------------------ coming and going

    private void enter(Player p) {
        if (!installed && !p.hasPermission("smppolish.admin")) {
            p.kick(Component.text("brawl isn't set up yet", Brand.IRON));
            return;
        }
        if (!builder(p)) p.setGameMode(GameMode.ADVENTURE);
        match.join(p.getUniqueId());
        carryOut();
    }

    /** An op looking after the map. */
    private static boolean builder(Player p) {
        return p.getGameMode() == GameMode.CREATIVE && p.hasPermission("smppolish.admin");
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onJoin(PlayerJoinEvent e) {
        if (world != null) enter(e.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onQuit(PlayerQuitEvent e) {
        Player p = e.getPlayer();
        boolean trouble = !p.isOnGround() && ground(p.getLocation()) > 6 || hits.credit(p) != null && p.getHealth() <= 6;
        hits.forget(p);
        arena.gone(p);
        view.gone(p);
        onPlate.remove(p.getUniqueId());
        match.quit(p.getUniqueId(), trouble);
        carryOut();
    }

    /** Blocks down to something to stand on. */
    private int ground(Location l) {
        for (int d = 0; d < 40; d++) if (world.getBlockAt(l.getBlockX(), l.getBlockY() - d, l.getBlockZ()).isSolid()) return d;
        return 40;
    }

    /** Can't happen in a fight (BrawlHits); /kill by an op, for one. */
    @EventHandler(priority = EventPriority.HIGHEST)
    void onDeath(PlayerDeathEvent e) {
        e.getDrops().clear();
        e.deathMessage(null);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    void onRespawn(PlayerRespawnEvent e) {
        e.setRespawnLocation(at(Arenas.LOBBY, 90));
        Player p = e.getPlayer();
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!p.isOnline()) return;
            match.died(p.getUniqueId());
            carryOut();
        });
    }

    // ------------------------------------------------------------------ BrawlHits.Host

    @Override
    public boolean fighting(Player p) {
        Match.Seat s = match.seat(p.getUniqueId());
        return s != null && s.state() == State.FIGHT;
    }

    @Override
    public void fell(Player p, Player by) {
        if (!fighting(p)) return;
        match.died(p.getUniqueId(), by == null ? null : by.getUniqueId());
        carryOut();
    }

    /** The hammer breaks with its second hit; everything else lasts forever. */
    void usedWeapon(Player p, ItemStack held) {
        Integer left = held.isEmpty() ? null : held.getPersistentDataContainer().get(gear.usesKey, PersistentDataType.INTEGER);
        if (left == null) return;
        if (left <= 1) {
            p.getInventory().setItemInMainHand(null);
            p.getWorld().playSound(p.getLocation(), org.bukkit.Sound.ENTITY_ITEM_BREAK, 1, 1);
            return;
        }
        held.editPersistentDataContainer(c -> c.set(gear.usesKey, PersistentDataType.INTEGER, left - 1));
        if (held.getItemMeta() instanceof Damageable d) {
            d.setDamage(d.hasMaxDamage() ? d.getMaxDamage() / 2 : 780);
            held.setItemMeta(d);
        }
        p.getInventory().setItemInMainHand(held);
    }

    // ------------------------------------------------------------------ every tick

    private void tick() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            Match.Seat s = match.seat(p.getUniqueId());
            if (s == null || builder(p)) continue;
            Location l = p.getLocation();
            if (s.state() == State.FIGHT ? l.getY() < floor() : l.getY() < 50) fellOut(p, s);
            else if (s.state() == State.LOBBY || s.state() == State.COLOUR) plates(p, s, l);
        }
        match.tick();
        carryOut();
        arena.tick();
        view.tick();
    }

    /** Under every arena there is only the void; whoever is this low doesn't come back up. */
    private double floor() {
        return Arenas.ALL.get(Math.max(0, match.arena())).floor();
    }

    private void fellOut(Player p, Match.Seat s) {
        if (s.state() == State.FIGHT) fell(p, hits.credit(p));
        else match.died(p.getUniqueId());
    }

    private void plates(Player p, Match.Seat s, Location l) {
        int x = l.getBlockX(), z = l.getBlockZ();
        int key = x == -7 && l.getY() < 66 ? z : Integer.MIN_VALUE;
        Integer before = onPlate.put(p.getUniqueId(), key);
        if (key == Integer.MIN_VALUE || before != null && before == key) return;
        if (s.state() == State.LOBBY) match.colour(p.getUniqueId(), Arenas.colourPlate(x, z));
        else match.fighter(p.getUniqueId(), Arenas.fighterPlate(x, z));
    }

    @EventHandler
    void onUse(PlayerInteractEvent e) {
        Block b = e.getClickedBlock();
        Player p = e.getPlayer();
        if (builder(p)) return;
        if (e.getAction() == Action.RIGHT_CLICK_BLOCK && e.getHand() == EquipmentSlot.HAND && b != null) {
            int which = Arenas.button(b.getX(), b.getY(), b.getZ());
            if (which > -2) {
                e.setCancelled(true);
                match.arena(p.getUniqueId(), which);
                carryOut();
                return;
            }
        }
        ItemStack it = e.getItem();
        if (it != null && fighting(p) && (e.getAction() == Action.RIGHT_CLICK_AIR || e.getAction() == Action.RIGHT_CLICK_BLOCK)) {
            Drops d = gear.drop(it);
            if (d != null && d.mob() != null) {
                e.setCancelled(true);
                arena.release(p, d, it, b == null ? null : b.getRelative(e.getBlockFace()).getLocation());
            }
        }
    }

    // ------------------------------------------------------------------ what Match decided

    void carryOut() {
        for (Effect e : match.drain()) {
            switch (e) {
                case Effect.Say s -> {
                    if (!BrawlView.SHOWN_ABOVE.contains(s.key())) for (Player p : Bukkit.getOnlinePlayers()) line(p, s.key(), s.who(), s.n());
                }
                case Effect.Tell t -> {
                    Player p = Bukkit.getPlayer(t.to());
                    if (p != null) line(p, t.key(), t.who(), t.n());
                }
                case Effect.Move m -> {
                    Player p = Bukkit.getPlayer(m.who());
                    if (p != null) move(p, m.place(), m.spot());
                }
                case Effect.Dress d -> {
                    Player p = Bukkit.getPlayer(d.who());
                    if (p != null) {
                        undress(p);
                        gear.dress(p, d.fighter());
                        view.dressed(p, d.fighter());
                    }
                }
                case Effect.Undress u -> {
                    Player p = Bukkit.getPlayer(u.who());
                    if (p != null) undress(p);
                }
                case Effect.Protect pr -> {
                    Player p = Bukkit.getPlayer(pr.who());
                    if (p != null) p.addPotionEffect(new PotionEffect(PotionEffectType.RESISTANCE, pr.ticks(), 4, false, true, true));
                }
                case Effect.Lamps l -> {
                    if (match.arena() >= 0) lamps(Arenas.ALL.get(match.arena()), l.colour(), l.lives());
                }
                case Effect.Door d -> door(d.colour(), d.open());
                case Effect.Prepare p -> arena.prepare(Arenas.ALL.get(p.arena()));
                case Effect.Count c -> book.count(c.who(), Bukkit.getOfflinePlayer(c.who()).getName(), c.what());
                case Effect.Live l -> arena.live(l.arena() < 0 ? null : Arenas.ALL.get(l.arena()), l.on());
            }
            view.did(e);
        }
    }

    /** Chat, in the player's colour. {@code n}: seconds, a count, or the number of a fighter or an arena. */
    private void line(Player to, String key, UUID who, int n) {
        Match.Seat s = who == null ? null : match.seat(who);
        int c = key.equals("colour") || key.equals("out") || key.equals("winner") ? n : s == null ? 0 : s.colour();
        String name = who == null ? "" : java.util.Objects.requireNonNullElse(Bukkit.getOfflinePlayer(who).getName(), "?");
        TagResolver[] v = {Placeholder.component("player", Component.text(name, COLOURS[c]).decorate(TextDecoration.BOLD)),
                Placeholder.component("number", Component.text("P" + c, COLOURS[c]).decorate(TextDecoration.BOLD)),
                Placeholder.unparsed("n", String.valueOf(n)),
                Placeholder.unparsed("fighter", gear.text("fighters", Fighter.values()[Math.floorMod(n, Fighter.values().length)].id())),
                Placeholder.unparsed("arena", gear.text("arenas", Arenas.ALL.get(Math.floorMod(n, Arenas.ALL.size())).id()))};
        plugin.messenger().send(to, plugin.messenger().keyFor(to, "brawl-" + key), Messenger.Channel.CHAT, v);
    }

    /** The spot in one of the three rooms, beside whoever already stands there: after a round all four come back at once. */
    private Location room(Player p, Point room) {
        return at(Arenas.beside(room, q -> p.getWorld().getPlayers().stream().anyMatch(o -> o != p && !o.isDead()
                && o.getGameMode() != GameMode.SPECTATOR && Math.abs(o.getX() - q.x() - .5) < .8 && Math.abs(o.getZ() - q.z() - .5) < .8
                && Math.abs(o.getY() - q.y()) < 2)), 90);
    }

    private void move(Player p, Effect.Place place, int spot) {
        Arena a = Arenas.ALL.get(Math.max(0, match.arena()));
        Location to = switch (place) {
            case LOBBY -> room(p, Arenas.LOBBY);
            case FIGHTERS -> room(p, Arenas.FIGHTERS);
            case ARENAS -> room(p, Arenas.ARENA_ROOM);
            case PODIUM -> at(a.podium(spot), 90);
            case SPAWN -> {
                Point s = a.spawns().get(spot);
                yield at(s, (float) Math.toDegrees(Math.atan2(-(a.middle().x() - s.x()), a.middle().z() - s.z())));
            }
            case ABOVE -> at(a.above(), 90);
        };
        if (p.isDead()) return;                       // onRespawn puts them right
        p.setFallDistance(0);
        p.setVelocity(new Vector());
        p.teleport(to);
        State st = match.seat(p.getUniqueId()) == null ? null : match.seat(p.getUniqueId()).state();
        watcher(p, st == State.OUT || st == State.WATCH || st == State.DOWN);
        if (place == Effect.Place.SPAWN) {
            hits.fresh(p);
            arena.back(p);
        }
        onPlate.put(p.getUniqueId(), Integer.MIN_VALUE);
    }

    /** Watchers fly, are seen by nobody and touch nothing. */
    private void watcher(Player p, boolean on) {
        if (builder(p)) return;
        GameMode want = on ? GameMode.SPECTATOR : GameMode.ADVENTURE;
        if (p.getGameMode() != want) p.setGameMode(want);
    }

    private void undress(Player p) {
        if (builder(p)) return;
        p.getInventory().clear();
        p.setItemOnCursor(null);
        for (PotionEffect e : p.getActivePotionEffects()) p.removePotionEffect(e.getType());
        p.setHealth(20);
        p.setFoodLevel(20);
        p.setSaturation(5);
        p.setExhaustion(0);
        p.setFireTicks(0);
        hits.forget(p);
    }

    @EventHandler(ignoreCancelled = true)
    void onPickup(EntityPickupItemEvent e) {
        if (!(e.getEntity() instanceof Player p) || !fighting(p)) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    void onDropItem(PlayerDropItemEvent e) {
        if (e.getItemDrop().getItemStack().getPersistentDataContainer().has(gear.kitKey, PersistentDataType.STRING)) e.setCancelled(true);
    }

    /** The mask and the armour stay on. */
    @EventHandler(ignoreCancelled = true)
    void onClick(InventoryClickEvent e) {
        if (builder((Player) e.getWhoClicked())) return;
        if (e.getSlotType() == org.bukkit.event.inventory.InventoryType.SlotType.ARMOR) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    void onSwap(PlayerSwapHandItemsEvent e) {
        e.setCancelled(true);
    }
}
