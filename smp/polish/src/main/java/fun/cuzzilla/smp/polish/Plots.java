package fun.cuzzilla.smp.polish;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.tree.LiteralCommandNode;
import fun.cuzzilla.smp.polish.core.CommandNames;
import fun.cuzzilla.smp.polish.core.plot.EditCommands;
import fun.cuzzilla.smp.polish.core.plot.EditShape;
import fun.cuzzilla.smp.polish.core.plot.PlotBook;
import fun.cuzzilla.smp.polish.core.plot.PlotGrid;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.GameMode;
import org.bukkit.GameRules;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerCommandSendEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.world.ChunkLoadEvent;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.mojang.brigadier.Command.SINGLE_SUCCESS;

/**
 * The plot server (docs/PLOTWORLD-PLAN.md): its own small Paper, compose service "plots", up only while someone is on it.
 * Everyone gets a plot on arrival, a second one on request, and may let friends build. Who may change what is
 * {@link PlotGuard}'s, WorldEdit is {@link PlotWorldEdit}'s, saving a build is {@link Builds}'s (this class tells it who
 * owns what). Active only with {@code plots.server: true} (plots/polish.yml).
 */
final class Plots implements Listener {
    /** The plots and their owners, beside data.yml. */
    static final String FILE = "plots.json";
    private static final long CLEAR_ASK_MS = 30_000;
    private static final int DEFAULT_IDLE_MINUTES = 10;

    private final SmpPolish plugin;
    private PlotBook book = new PlotBook();
    /** plots.json couldn't be read: nobody builds and nothing is written until someone has looked at it. */
    private boolean broken;
    private World world;
    private PlotWorldEdit worldEdit;                    // null without FastAsyncWorldEdit
    private final Map<UUID, PlotGrid.Cell> standing = new HashMap<>();
    private final Map<UUID, Asked> clearing = new HashMap<>();
    private long emptySince = -1;
    private final long idleMs;

    private record Asked(PlotGrid.Cell plot, long at) {}

    Plots(SmpPolish plugin) {
        this.plugin = plugin;
        this.idleMs = idle(System.getenv("SMP_PLOTS_IDLE_MINUTES")) * 60_000L;
        if (!active()) return;
        load();
        Bukkit.getScheduler().runTask(plugin, () -> setUp(Bukkit.getWorlds().getFirst()));
        Bukkit.getScheduler().runTaskTimer(plugin, this::stopWhenEmpty, 100, 100);
        if (Bukkit.getPluginManager().getPlugin("FastAsyncWorldEdit") != null) {
            worldEdit = new PlotWorldEdit(plugin, this);
            Bukkit.getPluginManager().registerEvents(worldEdit, plugin);
        } else plugin.getLogger().warning("plots: FastAsyncWorldEdit isn't here: no // commands, no /plot clear");
        // whose box is it: the owner of the one plot it lies in, never a friend (decided 2026-12-27)
        plugin.builds().plots((who, w, box) -> {
            PlotGrid.Cell c = EditShape.plotOf(box);
            PlotBook.Plot p = c == null || world == null || !world.getName().equals(w) ? null : book.get(c);
            return p != null && p.owner().equals(who);
        });
        if (plugin.testHooks().active()) testHooks();
    }

    static int idle(String env) {
        try {
            return env == null || env.isBlank() ? DEFAULT_IDLE_MINUTES : Math.max(0, Integer.parseInt(env.strip()));
        } catch (NumberFormatException e) {
            return DEFAULT_IDLE_MINUTES;
        }
    }

    boolean active() { return plugin.settings().on("plots.server"); }

    PlotBook book() { return book; }

    /** They are in the plot world (there is no other one here, but nothing may depend on that). */
    boolean here(Player p) { return here(p.getWorld()); }

    boolean here(World w) { return world != null && world.equals(w); }

    /** May this player change blocks on this plot? Any thread. */
    boolean mayBuild(UUID who, PlotGrid.Cell c) {
        PlotBook.Plot p = c == null || broken ? null : book.get(c);
        return p != null && p.mayBuild(who);
    }

    // ------------------------------------------------------------------ the list
    private Path file() { return plugin.getDataFolder().toPath().resolve(FILE); }

    private void load() {
        try {
            if (Files.exists(file())) book = PlotBook.read(Files.readString(file()));
        } catch (IOException | RuntimeException e) {
            broken = true;
            plugin.getLogger().log(java.util.logging.Level.SEVERE, "plots: " + FILE + " can't be read: nobody can build until it is repaired "
                    + "(plots/README.md)", e);
            plugin.relay().admin("plots: " + FILE + " can't be read. Nobody can build there until it is restored from a backup (plots/README.md).");
        }
    }

    private void save() {
        if (broken) return;
        Path tmp = file().resolveSibling(FILE + ".tmp");
        try {
            Files.writeString(tmp, book.write(), StandardCharsets.UTF_8);
            try (var ch = java.nio.channels.FileChannel.open(tmp, java.nio.file.StandardOpenOption.WRITE)) { ch.force(true); }
            Files.move(tmp, file(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            plugin.getLogger().log(java.util.logging.Level.SEVERE, "plots: could not write " + FILE, e);
            plugin.relay().admin("plots: could not write " + FILE + ": " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ the world
    private void setUp(World w) {
        world = w;
        w.setGameRule(GameRules.ADVANCE_TIME, false);
        w.setGameRule(GameRules.ADVANCE_WEATHER, false);
        w.setGameRule(GameRules.SPAWN_MOBS, false);
        w.setGameRule(GameRules.SPAWN_MONSTERS, false);
        w.setGameRule(GameRules.MOB_GRIEFING, false);
        w.setGameRule(GameRules.IMMEDIATE_RESPAWN, true);
        w.setGameRule(GameRules.KEEP_INVENTORY, true);
        w.setGameRule(GameRules.FALL_DAMAGE, false);
        w.setGameRule(GameRules.SHOW_ADVANCEMENT_MESSAGES, false);
        w.setGameRule(GameRules.SHOW_DEATH_MESSAGES, false);
        w.setTime(6000);
        w.setStorm(false);
        w.setSpawnLocation(new Location(w, PlotGrid.SIZE + PlotGrid.ROAD / 2.0, PlotGrid.GROUND_Y + 1, PlotGrid.SIZE + PlotGrid.ROAD / 2.0));
        for (Chunk c : w.getLoadedChunks()) road(c);              // the spawn chunks came before this plugin listened
        border();
        plugin.getLogger().info("plots: " + book.all().size() + " plots, " + PlotGrid.SIZE + " blocks wide" + (broken ? " (LIST UNREADABLE)" : ""));
    }

    /** Room for the plots there are and two rings more: nobody can fly off and fill the disk with empty world. */
    private void border() {
        int ring = 2;
        for (PlotBook.Plot p : book.all()) ring = Math.max(ring, Math.max(Math.abs(p.cell().x()), Math.abs(p.cell().z())));
        world.getWorldBorder().setCenter(PlotGrid.SIZE / 2.0, PlotGrid.SIZE / 2.0);
        world.getWorldBorder().setSize((2 * (ring + 2) + 1) * PlotGrid.PITCH);
    }

    @EventHandler
    void onChunk(ChunkLoadEvent e) {
        if (active() && e.isNewChunk() && e.getWorld().equals(Bukkit.getWorlds().getFirst())) road(e.getChunk());
    }

    /** Paves a road chunk once (the generator makes grass everywhere). */
    private void road(Chunk c) {
        if (!PlotGrid.roadChunk(c.getX(), c.getZ()) || c.getBlock(8, PlotGrid.GROUND_Y, 8).getType() != Material.GRASS_BLOCK) return;
        BlockData way = Material.DEEPSLATE_TILES.createBlockData(), kerb = Material.POLISHED_DEEPSLATE.createBlockData();
        int bx = c.getX() << 4, bz = c.getZ() << 4;
        for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++)
            c.getBlock(x, PlotGrid.GROUND_Y, z).setBlockData(PlotGrid.kerb(bx + x, bz + z) ? kerb : way, false);
    }

    /** Just inside the plot's south edge, looking over it; on top of whatever stands there. */
    private void go(Player p, PlotGrid.Cell c) {
        int x = c.minX() + PlotGrid.SIZE / 2, z = c.maxZ() - 2;
        world.getChunkAtAsync(x >> 4, z >> 4).thenAccept(chunk -> {      // (Paper completes it on the main thread)
            if (!p.isOnline()) return;
            int y = Math.max(world.getHighestBlockYAt(x, z), PlotGrid.MIN_Y) + 1;
            p.leaveVehicle();
            p.teleport(new Location(world, x + 0.5, y, z + 0.5, 180, 10));
        });
    }

    // ------------------------------------------------------------------ people
    @EventHandler(priority = EventPriority.HIGH)
    void onJoin(PlayerJoinEvent e) {
        if (!active()) return;
        Player p = e.getPlayer();
        p.setGameMode(GameMode.CREATIVE);
        p.setAllowFlight(true);
        boolean news = !broken && book.seen(p.getUniqueId(), p.getName());
        Bukkit.getScheduler().runTask(plugin, () -> arrive(p, news));
    }

    private void arrive(Player p, boolean news) {
        if (!p.isOnline()) return;
        if (broken) {
            say(p, "plot-broken");
            return;
        }
        boolean first = book.of(p.getUniqueId()).isEmpty();
        if (first) book.claim(p.getUniqueId());
        if (first || news) save();
        if (first) border();
        if (first || PlotGrid.at(p.getLocation().getBlockX(), p.getLocation().getBlockZ()) == null) go(p, book.of(p.getUniqueId()).getFirst().cell());
        // the whole welcome once per player, ever; every later join a single line (the other side servers' rule)
        say(p, plugin.hints().firstTime(p, "plots-welcome") ? "plot-welcome" : "plot-welcome-short");
        Bukkit.getScheduler().runTaskLater(plugin, () -> { if (p.isOnline()) entered(p, p.getLocation()); }, 60);
    }

    @EventHandler
    void onQuit(PlayerQuitEvent e) {
        standing.remove(e.getPlayer().getUniqueId());
        clearing.remove(e.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    void onRespawn(PlayerRespawnEvent e) {
        if (!active() || book.of(e.getPlayer().getUniqueId()).isEmpty()) return;
        PlotGrid.Cell c = book.of(e.getPlayer().getUniqueId()).getFirst().cell();
        e.setRespawnLocation(new Location(world, c.minX() + PlotGrid.SIZE / 2.0, PlotGrid.GROUND_Y + 1, c.maxZ() - 2));
    }

    /** Fell out of the world's bottom (they dug... or no-clipped): home, never a death screen. */
    @EventHandler(ignoreCancelled = true)
    void onMove(PlayerMoveEvent e) {
        if (!active() || !e.hasChangedBlock()) return;
        if (e.getTo().getY() < PlotGrid.MIN_Y - 8 && !book.of(e.getPlayer().getUniqueId()).isEmpty())
            go(e.getPlayer(), book.of(e.getPlayer().getUniqueId()).getFirst().cell());
        entered(e.getPlayer(), e.getTo());
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.MONITOR)
    void onTeleport(PlayerTeleportEvent e) { if (active() && here(e.getTo().getWorld())) entered(e.getPlayer(), e.getTo()); }

    @EventHandler
    void onWorld(PlayerChangedWorldEvent e) { standing.remove(e.getPlayer().getUniqueId()); }

    /** Whose plot this is, on the action bar, once each time they walk or fly onto one. */
    private void entered(Player p, Location to) {
        PlotGrid.Cell c = PlotGrid.at(to.getBlockX(), to.getBlockZ());
        if (java.util.Objects.equals(standing.get(p.getUniqueId()), c)) return;
        standing.put(p.getUniqueId(), c);
        if (c == null || plugin.hints().holdsActionBar(p)) return;
        PlotBook.Plot plot = book.get(c);
        String key = plot == null ? "plot-enter-free" : plot.owner().equals(p.getUniqueId()) ? "plot-enter-own"
                : plot.mayBuild(p.getUniqueId()) ? "plot-enter-friend" : "plot-enter";
        plugin.messenger().send(p, key, Messenger.Channel.ACTIONBAR, Placeholder.unparsed("name", plot == null ? "" : book.name(plot.owner())));
    }

    // ------------------------------------------------------------------ /plot
    LiteralCommandNode<CommandSourceStack> node() {
        SuggestionProvider<CommandSourceStack> owners = (c, b) -> {
            Set<String> names = new java.util.TreeSet<>();
            for (PlotBook.Plot p : book.all()) names.add(book.name(p.owner()));
            for (String n : names) if (n.toLowerCase(java.util.Locale.ROOT).startsWith(b.getRemainingLowerCase())) b.suggest(n);
            return b.buildFuture();
        };
        SuggestionProvider<CommandSourceStack> friends = (c, b) -> {
            if (c.getSource().getExecutor() instanceof Player p && !book.of(p.getUniqueId()).isEmpty())
                for (UUID f : book.of(p.getUniqueId()).getFirst().friends().keySet()) b.suggest(friendName(p, f));
            return b.buildFuture();
        };
        return Commands.literal("plot")
                .requires(s -> active() && s.getExecutor() instanceof Player)
                .executes(c -> { say(player(c), "plot-usage"); return SINGLE_SUCCESS; })
                .then(Commands.literal("home")
                        .executes(c -> home(player(c), 1))
                        .then(Commands.argument("which", IntegerArgumentType.integer(1, PlotBook.EACH))
                                .executes(c -> home(player(c), IntegerArgumentType.getInteger(c, "which")))))
                .then(Commands.literal("claim").executes(c -> claim(player(c))))
                .then(Commands.literal("visit").then(Commands.argument("name", StringArgumentType.word()).suggests(owners)
                        .executes(c -> visit(player(c), name(c), 1))
                        .then(Commands.argument("which", IntegerArgumentType.integer(1, PlotBook.EACH))
                                .executes(c -> visit(player(c), name(c), IntegerArgumentType.getInteger(c, "which"))))))
                .then(Commands.literal("add").then(Commands.argument("name", StringArgumentType.word()).suggests(owners)
                        .executes(c -> add(player(c), name(c)))))
                .then(Commands.literal("remove").then(Commands.argument("name", StringArgumentType.word()).suggests(friends)
                        .executes(c -> remove(player(c), name(c)))))
                .then(Commands.literal("clear")
                        .executes(c -> clear(player(c), false))
                        .then(Commands.literal("yes").executes(c -> clear(player(c), true))))
                .build();
    }

    /** The // commands, on this server only. */
    List<LiteralCommandNode<CommandSourceStack>> editNodes() { return worldEdit == null ? List.of() : worldEdit.nodes(); }

    private static Player player(CommandContext<CommandSourceStack> c) { return (Player) c.getSource().getExecutor(); }

    private static String name(CommandContext<CommandSourceStack> c) { return StringArgumentType.getString(c, "name"); }

    /** Their name now if they have been here since, else the one they were added under. */
    private String friendName(Player owner, UUID friend) {
        String now = book.name(friend);
        return "?".equals(now) ? book.of(owner.getUniqueId()).getFirst().friends().getOrDefault(friend, "?") : now;
    }

    private int home(Player p, int n) {
        List<PlotBook.Plot> mine = book.of(p.getUniqueId());
        if (broken) { say(p, "plot-broken"); return 0; }
        if (mine.size() < n) { say(p, "plot-no-second"); return 0; }
        go(p, mine.get(n - 1).cell());
        return SINGLE_SUCCESS;
    }

    private int claim(Player p) {
        if (broken) { say(p, "plot-broken"); return 0; }
        PlotBook.Plot c = book.claimLikeFirst(p.getUniqueId());
        if (c == null) { say(p, "plot-enough", "n", PlotBook.EACH); return 0; }
        save();
        border();
        go(p, c.cell());
        say(p, "plot-claimed");
        return SINGLE_SUCCESS;
    }

    private int visit(Player p, String name, int n) {
        UUID who = book.find(name);
        List<PlotBook.Plot> theirs = who == null ? List.of() : book.of(who);
        if (theirs.size() < n) { say(p, theirs.isEmpty() ? "plot-nobody" : "plot-visit-no-second", "name", theirs.isEmpty() ? name : book.name(who)); return 0; }
        go(p, theirs.get(n - 1).cell());
        return SINGLE_SUCCESS;
    }

    private int add(Player p, String name) {
        if (broken) { say(p, "plot-broken"); return 0; }
        UUID who = book.find(name);
        if (who == null) { say(p, "plot-nobody", "name", name); return 0; }
        String known = book.name(who);
        PlotBook.Change c = book.add(p.getUniqueId(), who, known);
        say(p, "plot-add-" + c.name().toLowerCase(java.util.Locale.ROOT).replace('_', '-'), "name", known, "n", PlotBook.MAX_FRIENDS);
        if (c != PlotBook.Change.DONE) return 0;
        save();
        Player friend = Bukkit.getPlayer(who);
        if (friend != null) say(friend, "plot-added-you", "name", p.getName());
        return SINGLE_SUCCESS;
    }

    private int remove(Player p, String name) {
        if (broken) { say(p, "plot-broken"); return 0; }
        UUID who = book.find(name);
        PlotBook.Change c = who == null ? PlotBook.Change.NOT_ADDED : book.remove(p.getUniqueId(), who);
        if (c != PlotBook.Change.DONE) { say(p, "plot-remove-not-added", "name", name); return 0; }
        save();
        say(p, "plot-remove-done", "name", book.name(who));
        return SINGLE_SUCCESS;
    }

    private int clear(Player p, boolean yes) {
        PlotGrid.Cell c = PlotGrid.at(p.getLocation().getBlockX(), p.getLocation().getBlockZ());
        PlotBook.Plot plot = c == null ? null : book.get(c);
        if (broken || worldEdit == null) { say(p, "plot-broken"); return 0; }
        if (plot == null || !plot.owner().equals(p.getUniqueId())) { say(p, "plot-clear-not-yours"); return 0; }
        long now = plugin.clock().millis();
        Asked a = clearing.remove(p.getUniqueId());
        if (!yes || a == null || !a.plot.equals(c) || now - a.at > CLEAR_ASK_MS) {
            clearing.put(p.getUniqueId(), new Asked(c, now));
            say(p, "plot-clear-ask");
            return SINGLE_SUCCESS;
        }
        say(p, "plot-clearing");
        entities(c);
        worldEdit.clear(world, c, ok -> {
            entities(c);
            if (p.isOnline()) say(p, ok ? "plot-cleared" : "plot-we-failed");
        });
        return SINGLE_SUCCESS;
    }

    /** Everything but people goes, also from the chunks nobody has loaded. */
    private void entities(PlotGrid.Cell c) {
        for (int x = c.minX() >> 4; x <= c.maxX() >> 4; x++) for (int z = c.minZ() >> 4; z <= c.maxZ() >> 4; z++)
            world.getChunkAtAsync(x, z).thenAccept(chunk -> {
                for (Entity e : chunk.getEntities()) if (!(e instanceof Player)) e.remove();     // (loads its entities if need be)
            });
    }

    // ------------------------------------------------------------------ this server's own commands, nothing else
    private static final Set<String> SMP_ONLY = Set.of("flair", "stats", "warp", "vault", "trade", "image", "go", "kit", "spawn");

    private Set<String> own() {
        Set<String> own = new HashSet<>(Set.of("plot", "build"));
        if (worldEdit != null) own.addAll(EditCommands.names());
        return own;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    void onCommandTree(PlayerCommandSendEvent e) {
        if (!active() || e.getPlayer().hasPermission("smppolish.admin")) return;
        Set<String> own = own();
        e.getCommands().removeIf(c -> !CommandNames.sideServerShows(c, own));
        // FastAsyncWorldEdit's own listener has just taken "/set", "/copy", … away (its commands of these names need a permission
        // nobody has here): these are ours, and without them the client shows them red and offers nothing on Tab
        e.getCommands().addAll(own);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    void onCommand(PlayerCommandPreprocessEvent e) {
        if (!active() || e.getPlayer().hasPermission("smppolish.admin")) return;
        String label = EditCommands.label(e.getMessage());
        if (SMP_ONLY.contains(CommandNames.base(e.getMessage()))) {
            e.setCancelled(true);
            say(e.getPlayer(), "plot-not-here");
        } else if (!CommandNames.sideServerShows(label, own())) {
            // what isn't in the tree doesn't run either: FastAsyncWorldEdit answers "/we", "/worldedit version" and others without
            // asking for a permission, and "fastasyncworldedit:…" is one more way in
            e.setCancelled(true);
            say(e.getPlayer(), label.startsWith("/") ? "plot-we-unknown" : "plot-unknown", "word", "/" + label);
        }
    }

    // ------------------------------------------------------------------ up only while someone is on it
    private void stopWhenEmpty() {
        long now = plugin.clock().millis();
        if (idleMs == 0 || !Bukkit.getOnlinePlayers().isEmpty()) { emptySince = -1; return; }
        if (emptySince < 0) emptySince = now;
        else if (now - emptySince >= idleMs) {
            plugin.getLogger().info("plots: nobody here for " + idleMs / 60_000 + " minutes, stopping");
            Bukkit.shutdown();
        }
    }

    void shutdown() { if (worldEdit != null) worldEdit.shutdown(); }

    void say(Player p, String key, Object... values) {
        TagResolver[] tags = new TagResolver[values.length / 2];
        for (int i = 0; i < tags.length; i++) tags[i] = Placeholder.unparsed((String) values[2 * i], String.valueOf(values[2 * i + 1]));
        plugin.messenger().send(p, key, Messenger.Channel.CHAT, tags);
    }

    // ------------------------------------------------------------------ test hooks (SMP_POLISH_TEST=1 only)
    private void testHooks() {
        plugin.testHooks().state("plots", a -> {
            List<Object> out = new ArrayList<>();
            for (PlotBook.Plot p : book.all()) out.add(Map.of("x", p.cell().x(), "z", p.cell().z(), "owner", book.name(p.owner()),
                    "friends", new java.util.TreeSet<>(p.friends().values())));
            return Map.of("plots", out, "broken", broken, "world", world == null ? "" : world.getName(),
                    "border", world == null ? 0 : world.getWorldBorder().getSize());
        });
        // x1 y1 z1 x2 y2 z2 -> one number for every block state in the box, and how many aren't air
        plugin.testHooks().state("plot-digest", a -> {
            int[] b = java.util.Arrays.stream(a.split(" ")).mapToInt(Integer::parseInt).toArray();
            long hash = 1125899906842597L, blocks = 0;
            Map<BlockData, Integer> known = new HashMap<>();
            Map<String, Integer> kinds = new java.util.TreeMap<>();                 // what a difference is made of
            for (int cx = b[0] >> 4; cx <= b[3] >> 4; cx++) for (int cz = b[2] >> 4; cz <= b[5] >> 4; cz++) {
                var shot = world.getChunkAt(cx, cz).getChunkSnapshot(false, false, false);
                for (int y = b[1]; y <= b[4]; y++) {
                    if (shot.isSectionEmpty((y - world.getMinHeight()) >> 4)) continue;
                    for (int x = Math.max(b[0], cx << 4); x <= Math.min(b[3], (cx << 4) + 15); x++)
                        for (int z = Math.max(b[2], cz << 4); z <= Math.min(b[5], (cz << 4) + 15); z++) {
                            BlockData d = shot.getBlockData(x & 15, y, z & 15);
                            if (d.getMaterial().isAir()) continue;
                            blocks++;
                            kinds.merge(d.getMaterial().getKey().getKey(), 1, Integer::sum);
                            hash = 31 * (31 * (31 * (31 * hash + x) + y) + z) + known.computeIfAbsent(d, k -> k.getAsString().hashCode());
                        }
                }
            }
            return Map.of("hash", Long.toHexString(hash), "blocks", blocks, "kinds", kinds);
        });
        plugin.testHooks().state("plot-things", a -> {           // every entity that isn't a player, and the plot it is in
            List<Object> out = new ArrayList<>();
            for (Entity e : world.getEntities()) if (!(e instanceof Player)) {
                Location l = e.getLocation();
                PlotGrid.Cell c = PlotGrid.at(l.getBlockX(), l.getBlockZ());
                out.add(Map.of("type", e.getType().getKey().getKey(), "x", l.getX(), "y", l.getY(), "z", l.getZ(), "plot", c == null ? "" : c.x() + "," + c.z()));
            }
            return Map.of("things", out);
        });
        plugin.testHooks().state("plot-labels", a -> {           // every command word FastAsyncWorldEdit itself registered
            Set<String> out = new java.util.TreeSet<>();
            Bukkit.getCommandMap().getKnownCommands().forEach((k, v) -> {
                if (k.startsWith("fastasyncworldedit:")) out.add(k);
            });
            return Map.of("labels", out, "all", new java.util.TreeSet<>(Bukkit.getCommandMap().getKnownCommands().keySet()), "ours", own());
        });
        plugin.testHooks().state("plot-ticks", a -> {            // how long the last 100 ticks took, ms
            long[] t = Bukkit.getTickTimes().clone();
            java.util.Arrays.sort(t);
            return Map.of("worst", t[t.length - 1] / 1e6, "p95", t[t.length * 95 / 100] / 1e6, "median", t[t.length / 2] / 1e6);
        });
    }
}
