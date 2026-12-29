package fun.cuzzilla.smp.polish;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.tree.LiteralCommandNode;
import fun.cuzzilla.smp.polish.core.Landmarks;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.GameMode;
import org.bukkit.GameRules;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerCommandSendEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.persistence.PersistentDataType;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Level;

import static com.mojang.brigadier.Command.SINGLE_SUCCESS;

/**
 * "Season 0" (owner, batch 3): last year's world, open forever as a museum, on its OWN small server (the compose
 * service "museum"), never inside the SMP: the owner didn't want an escape hatch where people play. Players reach it
 * from the site ("Season 0" next to Play); the gateway routes that connection to the museum server.
 * <p>
 * Active only when {@code season0.server: true} (the museum server's private config). Then every world on this server
 * is last year's: everyone (but ops) is a spectator, nothing is saved (auto-save off: chunk conversions and wandering
 * mobs never write back), missing chunks stay empty (tools/season0_void.py set every dimension to an empty flat generator),
 * time and weather stand still, landmarks (the old Essentials warps) float as labels and {@code /go <place>} jumps
 * there. Meta in plugins/SmpPolish/season0/: warps/*.yml, usercache.json, logs.txt, spawn.txt.
 */
final class Season0 implements Listener {
    static final String LABEL_TAG = "smp-season0-label";
    static final String VISITORS_FILE = "visitors.txt";

    private final SmpPolish plugin;
    private final NamespacedKey labelKey;
    private List<Landmarks.Landmark> landmarks = List.of();
    private Map<String, String> owners = Map.of();      // uuid → old player name
    private String dates = "";
    private double[] oldSpawn;                          // spawn.txt "x y z" (the old level.dat spawn)
    /** Everyone who has come by (uuid per line in season0/visitors.txt): the tab list's "12 visitors so far". */
    private final java.util.Set<String> visitors = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Object visitorsFile = new Object();

    Season0(SmpPolish plugin) {
        this.plugin = plugin;
        this.labelKey = new NamespacedKey(plugin, "label");
        if (!active()) return;
        loadMeta();
        Bukkit.getScheduler().runTask(plugin, () -> {
            Bukkit.getWorlds().forEach(this::setUp);
            importImageFrame();
        });
        plugin.testHooks().state("season0", a -> {
            List<Map<String, Object>> ws = new ArrayList<>();
            for (World w : Bukkit.getWorlds()) ws.add(Map.of("name", w.getName(), "env", w.getEnvironment().name(),
                    "autosave", w.isAutoSave()));
            return Map.of("worlds", ws, "landmarks", landmarks.stream().map(Landmarks.Landmark::label).toList(), "dates", dates);
        });
    }

    /** Last year's name for a player (the old server's usercache): the museum's own cache never saw them. */
    String oldName(java.util.UUID id) {
        return owners.get(id.toString());
    }

    /** The museum server mode (config season0.server); the SMP itself never runs this. */
    boolean active() {
        return plugin.settings().on("season0.server");
    }

    private ConfigurationSection cfg() {
        return plugin.settings().merged().getConfigurationSection("season0");
    }

    // ------------------------------------------------------------------ meta
    private File metaDir() {
        return new File(plugin.getDataFolder(), "season0");
    }

    private void loadMeta() {
        File vf = new File(metaDir(), VISITORS_FILE);
        if (vf.isFile()) {
            try {
                for (String l : Files.readAllLines(vf.toPath())) if (!l.isBlank()) visitors.add(l.strip());
            } catch (IOException e) {
                plugin.getLogger().log(Level.WARNING, "season0: could not read " + VISITORS_FILE, e);
            }
        }
        Map<String, String> names = new HashMap<>();
        File cache = new File(metaDir(), "usercache.json");
        if (cache.isFile()) {
            try {
                for (var e : com.google.gson.JsonParser.parseString(Files.readString(cache.toPath())).getAsJsonArray()) {
                    var o = e.getAsJsonObject();
                    names.put(o.get("uuid").getAsString(), o.get("name").getAsString());
                }
            } catch (Exception e) {
                plugin.getLogger().log(Level.WARNING, "season0: could not read usercache.json", e);
            }
        }
        owners = names;
        List<Landmarks.Warp> ws = new ArrayList<>();
        File[] files = new File(metaDir(), "warps").listFiles((d, n) -> n.endsWith(".yml"));
        if (files != null)
            for (File f : files) {
                YamlConfiguration y = YamlConfiguration.loadConfiguration(f);
                ws.add(new Landmarks.Warp(y.getString("name", f.getName().replace(".yml", "")), y.getString("world-name", "world"),
                        y.getDouble("x"), y.getDouble("y"), y.getDouble("z"), (float) y.getDouble("yaw"),
                        (float) y.getDouble("pitch"), y.getString("lastowner", "")));
            }
        landmarks = Landmarks.group(ws, cfg().getDouble("merge-radius"));
        File sp = new File(metaDir(), "spawn.txt");
        if (sp.isFile()) {
            try {
                String[] p = Files.readString(sp.toPath()).strip().split("\\s+");
                oldSpawn = new double[] {Double.parseDouble(p[0]), Double.parseDouble(p[1]), Double.parseDouble(p[2])};
            } catch (Exception e) {
                plugin.getLogger().warning("season0: bad spawn.txt");
            }
        }
        File logs = new File(metaDir(), "logs.txt");
        if (logs.isFile()) {
            try {
                List<String> days = Files.readAllLines(logs.toPath()).stream()
                        .filter(l -> l.matches("\\d{4}-\\d{2}-\\d{2}-.*")).map(l -> l.substring(0, 10)).sorted().toList();
                if (!days.isEmpty())
                    dates = pretty(days.get(0)) + " – " + pretty(days.get(days.size() - 1)) + " " + days.get(0).substring(0, 4);
            } catch (IOException ignored) {
                // no dates then
            }
        }
        plugin.getLogger().info("season0: museum server, " + landmarks.size() + " landmarks from " + ws.size() + " warps");
    }

    private static String pretty(String ymd) {
        String[] m = {"jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec"};
        return Integer.parseInt(ymd.substring(8, 10)) + " " + m[Integer.parseInt(ymd.substring(5, 7)) - 1];
    }

    // ------------------------------------------------------------------ last year's ImageFrame pictures
    /**
     * The old server drew some maps with the ImageFrame plugin (pictures from links); without it those maps are blank.
     * Its data (meta/imageframe/data/<n>/data.json + PNGs) names each picture's map ids and size. Every map has its OWN
     * PNG: that map's tile, often bigger than 128² (ImageFrame kept the source resolution), so it's scaled to 128² and
     * stored under the SAME map id with our /image renderer; animated ones keep all their frames (same caps as /image
     * GIFs). Once per map (skipped when pixels exist). The first import (before 2026-12-05) blew up the top-left tile
     * across whole multi-map pictures; the TILES_V2 marker re-imports every still picture once to repair that.
     * season0.imageframe-skip: picture indices to leave out.
     */
    private void importImageFrame() {
        File root = new File(metaDir(), "imageframe/data");
        File[] dirs = root.listFiles(File::isDirectory);
        if (dirs == null || !plugin.settings().on("season0.imageframe")) return;
        java.util.Set<Integer> skip = new java.util.HashSet<>(cfg().getIntegerList("imageframe-skip"));
        File v2 = new File(root.getParentFile(), TILES_V2);
        boolean redo = !v2.exists();
        int done = 0;
        for (File d : dirs) {
            try {
                var j = com.google.gson.JsonParser.parseString(Files.readString(new File(d, "data.json").toPath())).getAsJsonObject();
                if (skip.contains(j.get("index").getAsInt())) continue;
                var maps = j.getAsJsonArray("mapdata");
                List<Integer> ids = new ArrayList<>();
                for (var m : maps) ids.add(m.getAsJsonObject().get("mapid").getAsInt());
                plugin.images().group(ids);                        // a moving one plays as one picture
                for (int k = 0; k < maps.size(); k++) {
                    var m = maps.get(k).getAsJsonObject();
                    int id = m.get("mapid").getAsInt();
                    if (m.has("images") && m.getAsJsonArray("images").size() > 1) {      // an animated picture
                        if (plugin.images().hasAnimation(id)) continue;
                        List<String> perTick = new ArrayList<>();
                        for (var e : m.getAsJsonArray("images")) perTick.add(e.getAsString());
                        var seq = fun.cuzzilla.smp.polish.core.Anim.collapse(perTick, 50);     // one entry per tick
                        var fast = fun.cuzzilla.smp.polish.core.Anim.atLeast(seq.delays(),
                                Math.max(20, plugin.settings().merged().getInt("image.min-frame-ms")));
                        var thin = fun.cuzzilla.smp.polish.core.Anim.thin(fast.delays(),
                                Math.max(2, plugin.settings().merged().getInt("image.max-frames")));
                        List<java.awt.image.BufferedImage> frames = new ArrayList<>();
                        for (int t : thin.keep()) {
                            java.awt.image.BufferedImage f = javax.imageio.ImageIO.read(new File(d, seq.images().get(fast.keep()[t])));
                            if (f != null && f.getWidth() == 128 && f.getHeight() == 128) frames.add(f);
                        }
                        if (frames.size() == thin.keep().length && frames.size() > 1) {
                            plugin.images().importAnimation(id, frames, thin.delays());
                            done++;
                            continue;
                        }
                    }
                    if (!redo && plugin.images().hasPixels(id)) continue;
                    String file = m.has("image") ? m.get("image").getAsString() : m.getAsJsonArray("images").get(0).getAsString();
                    java.awt.image.BufferedImage src = javax.imageio.ImageIO.read(new File(d, file));
                    if (src == null) continue;
                    plugin.images().importTile(id, src.getWidth() == 128 && src.getHeight() == 128 ? src : scaled(src, 128, 128));
                    done++;
                }
            } catch (Exception e) {
                plugin.getLogger().log(Level.WARNING, "season0: ImageFrame picture " + d.getName() + " skipped", e);
            }
        }
        if (done > 0) plugin.getLogger().info("season0: restored " + done + " ImageFrame map tiles");
        if (redo) {
            try {
                Files.writeString(v2.toPath(), "each ImageFrame map imported from its own tile PNG\n");
            } catch (java.io.IOException e) {
                plugin.getLogger().log(Level.WARNING, "season0: can't write " + v2, e);
            }
        }
    }

    /** Marker in the season0 meta dir: still pictures were (re)imported tile by tile. */
    static final String TILES_V2 = "imageframe-tiles-v2";

    private static java.awt.image.BufferedImage scaled(java.awt.image.BufferedImage src, int w, int h) {
        java.awt.image.BufferedImage out = new java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        var g = out.createGraphics();
        g.drawImage(src.getScaledInstance(w, h, java.awt.Image.SCALE_AREA_AVERAGING), 0, 0, null);
        g.dispose();
        return out;
    }

    // ------------------------------------------------------------------ worlds
    @EventHandler
    void onWorldLoad(WorldLoadEvent e) {
        if (active()) setUp(e.getWorld());
    }

    private void setUp(World w) {
        w.setAutoSave(false);
        w.setGameRule(GameRules.ADVANCE_TIME, false);
        w.setGameRule(GameRules.ADVANCE_WEATHER, false);
        w.setGameRule(GameRules.SPAWN_MOBS, false);
        w.setGameRule(GameRules.MOB_GRIEFING, false);
        w.setGameRule(GameRules.RANDOM_TICK_SPEED, 0);
        w.setGameRule(GameRules.FIRE_SPREAD_RADIUS_AROUND_PLAYER, 0);
        if (w.getEnvironment() == World.Environment.NORMAL) {
            w.setTime(cfg().getLong("time"));
            w.setStorm(false);
            w.setThundering(false);
        }
        for (Chunk c : w.getLoadedChunks()) labels(c);
    }

    /** Old world name ("world", "world_nether", "world_the_end") → this server's world. */
    private World worldFor(String oldName) {
        World.Environment env = oldName.endsWith("_nether") ? World.Environment.NETHER
                : oldName.endsWith("_the_end") ? World.Environment.THE_END : World.Environment.NORMAL;
        for (World w : Bukkit.getWorlds()) if (w.getEnvironment() == env) return w;
        return Bukkit.getWorlds().get(0);
    }

    private Location at(Landmarks.Warp w) {
        return new Location(worldFor(w.world()), w.x(), w.y(), w.z(), w.yaw(), w.pitch());
    }

    Location spawn() {
        World main = Bukkit.getWorlds().get(0);
        if (oldSpawn != null) return new Location(main, oldSpawn[0] + 0.5, oldSpawn[1] + 1, oldSpawn[2] + 0.5);
        return main.getSpawnLocation().add(0.5, 1, 0.5);
    }

    // ------------------------------------------------------------------ never written back
    /** Auto-save off isn't enough: unloading chunks still saves them, so they're dropped instead. */
    @EventHandler(priority = EventPriority.MONITOR)
    void onUnload(ChunkUnloadEvent e) {
        if (active()) e.setSaveChunk(false);
    }

    /**
     * Paper saves every world on shutdown even with auto-save off; plugins are disabled before that save, so every
     * loaded chunk is unloaded here WITHOUT saving first, leaving nothing to write.
     */
    void shutdown() {
        if (!active()) return;
        int n = 0;
        for (World w : Bukkit.getWorlds())
            for (Chunk c : w.getLoadedChunks()) if (c.unload(false)) n++;
        plugin.getLogger().info("season0: dropped " + n + " chunks unsaved on shutdown");
    }

    // ------------------------------------------------------------------ labels
    @EventHandler
    void onChunk(ChunkLoadEvent e) {
        if (active()) labels(e.getChunk());
    }

    private void labels(Chunk c) {
        if (!plugin.settings().on("season0.labels")) return;
        for (Landmarks.Landmark l : landmarks) {
            Location loc = at(l.at());
            if (!loc.getWorld().equals(c.getWorld()) || loc.getBlockX() >> 4 != c.getX() || loc.getBlockZ() >> 4 != c.getZ()) continue;
            boolean has = false;
            for (Entity e : c.getEntities())
                if (e.getScoreboardTags().contains(LABEL_TAG) && l.label().equals(e.getPersistentDataContainer().get(labelKey, PersistentDataType.STRING)))
                    has = true;
            if (has) continue;
            String owner = owners.getOrDefault(l.at().owner(), "");
            Component text = plugin.messenger().render(owner.isEmpty() ? "season0-label" : "season0-label-by", Messenger.Channel.ACTIONBAR,
                    Placeholder.unparsed("name", l.label()), Placeholder.unparsed("owner", owner));
            c.getWorld().spawn(loc.clone().add(0, cfg().getDouble("label-height"), 0), TextDisplay.class, d -> {
                d.setPersistent(false);
                d.addScoreboardTag(LABEL_TAG);
                d.getPersistentDataContainer().set(labelKey, PersistentDataType.STRING, l.label());
                d.text(text == null ? Component.text(l.label()) : text);
                d.setBillboard(Display.Billboard.CENTER);
                d.setShadowed(true);
                d.setViewRange((float) (cfg().getDouble("label-range") / 64.0));
                d.setBackgroundColor(org.bukkit.Color.fromARGB(96, 5, 6, 7));
            });
        }
    }

    // ------------------------------------------------------------------ visitors
    /** How many different people have visited (ops not counted). */
    int visitors() {
        return visitors.size();
    }

    /** Off the main thread; the whole (small) list each time, one writer at a time. */
    private void saveVisitors() {
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            synchronized (visitorsFile) {
                List<String> copy = new ArrayList<>(visitors);   // the set only grows: the latest copy has everyone
                try {
                    File dir = metaDir();
                    dir.mkdirs();
                    File tmp = new File(dir, VISITORS_FILE + ".tmp");
                    Files.write(tmp.toPath(), copy);
                    Files.move(tmp.toPath(), new File(dir, VISITORS_FILE).toPath(),
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
                } catch (IOException ex) {
                    plugin.getLogger().log(Level.WARNING, "season0: could not save " + VISITORS_FILE, ex);
                }
            }
        });
    }

    private boolean exempt(Player p) {
        return p.hasPermission("smppolish.admin");
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onJoin(PlayerJoinEvent e) {
        if (!active()) return;
        Player p = e.getPlayer();
        if (!exempt(p) && visitors.add(p.getUniqueId().toString())) saveVisitors();
        if (!exempt(p)) p.setGameMode(GameMode.SPECTATOR);
        if (!p.hasPlayedBefore()) p.teleport(spawn());
        p.showTitle(Title.title(Component.text("SEASON 0", Brand.GLOW), Component.text(dates.isEmpty() ? "last year" : dates, Brand.IRON),
                Title.Times.times(Duration.ofMillis(400), Duration.ofSeconds(3), Duration.ofSeconds(1))));
        plugin.messenger().send(p, plugin.hints().firstTime(p, "season0-welcome") ? "season0-welcome" : "season0-welcome-short", Messenger.Channel.CHAT);
    }

    /** Spectator, always: nothing here is playable. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    void onMode(PlayerGameModeChangeEvent e) {
        if (active() && e.getNewGameMode() != GameMode.SPECTATOR && !exempt(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onPortal(PlayerPortalEvent e) {
        if (active() && !exempt(e.getPlayer())) e.setCancelled(true);   // /go changes dimension instead
    }

    /** The SMP's player commands mean nothing here: only /go (and vanilla chat commands) are left. */
    private static final java.util.Set<String> SMP_ONLY = java.util.Set.of("flair", "stats", "warp", "vault", "trade", "image");

    @EventHandler(priority = EventPriority.HIGHEST)
    void onCommandTree(PlayerCommandSendEvent e) {
        if (active() && !exempt(e.getPlayer()))
            e.getCommands().removeIf(c -> !fun.cuzzilla.smp.polish.core.CommandNames.sideServerShows(c, java.util.Set.of("go")));
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    void onCommand(PlayerCommandPreprocessEvent e) {
        if (!active() || exempt(e.getPlayer())) return;
        String cmd = fun.cuzzilla.smp.polish.core.CommandNames.base(e.getMessage());  // "/smppolish:vault" too
        if (SMP_ONLY.contains(cmd)) {
            e.setCancelled(true);
            plugin.messenger().send(e.getPlayer(), "season0-not-here", Messenger.Channel.CHAT);
        }
    }

    /** /go [place]: the old spawn, or any landmark (tab lists them). Only on the museum server. */
    LiteralCommandNode<CommandSourceStack> node() {
        return Commands.literal("go")
                .requires(s -> active() && s.getExecutor() instanceof Player)
                .executes(c -> go((Player) c.getSource().getExecutor(), null))
                .then(Commands.argument("place", StringArgumentType.word())
                        .suggests((c, b) -> {
                            String r = b.getRemainingLowerCase();
                            for (var l : landmarks) if (l.label().toLowerCase(Locale.ROOT).startsWith(r)) b.suggest(l.label());
                            return b.buildFuture();
                        })
                        .executes(c -> go((Player) c.getSource().getExecutor(), StringArgumentType.getString(c, "place"))))
                .build();
    }

    private int go(Player p, String place) {
        Location dest;
        if (place == null) dest = spawn();
        else {
            Landmarks.Landmark l = Landmarks.find(landmarks, place);
            if (l == null) {
                plugin.messenger().send(p, "season0-unknown", Messenger.Channel.CHAT, Placeholder.unparsed("name", place));
                return 0;
            }
            dest = at(l.at());
        }
        p.teleport(dest);
        plugin.testHooks().log("SMPSEASON0", Map.of("event", "go", "player", p.getName(), "to", place == null ? "spawn" : place));
        return SINGLE_SUCCESS;
    }
}
