package fun.cuzzilla.smp.polish;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.tree.LiteralCommandNode;
import fun.cuzzilla.smp.polish.core.Anim;
import fun.cuzzilla.smp.polish.core.Dither;
import fun.cuzzilla.smp.polish.core.HttpLite;
import fun.cuzzilla.smp.polish.core.ImageFit;
import fun.cuzzilla.smp.polish.core.ImageSafety;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.GlowItemFrame;
import org.bukkit.entity.Hanging;
import org.bukkit.entity.Item;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.server.MapInitializeEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.MapMeta;
import org.bukkit.map.MapCanvas;
import org.bukkit.map.MapPalette;
import org.bukkit.map.MapRenderer;
import org.bukkit.map.MapView;
import org.bukkit.util.BoundingBox;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

import static com.mojang.brigadier.Command.SINGLE_SUCCESS;

/**
 * /image &lt;url&gt; [auto | &lt;w&gt; &lt;h&gt;] (owner, batch 2): any https picture becomes a w×h wall of maps (max 4×4) hung
 * on the wall the player looks at (looked-at block = top-left). Costs w×h empty maps + w×h item frames (glow frames
 * count too) from the inventory, taken only once the picture is ready and every spot is free.
 * <p>
 * Safety: https on port 443 only; DNS is resolved once, every address must be public (no LAN/loopback/metadata), and
 * the socket connects to exactly that address (TLS still verifies the host name); redirects are re-checked the same
 * way; size, time and pixel caps; downloads run off the main thread, at most a few at once, one per player, with a
 * cooldown. Every picture is logged (images.yml + server log) and can be blanked from the console:
 * {@code smppolish image list} / {@code smppolish image delete <n>}.
 * <p>
 * Pixels live in plugins/SmpPolish/images/&lt;mapId&gt;.bin (16384 palette bytes) and are drawn by our renderer,
 * re-attached whenever the server loads that map (MapInitializeEvent).
 */
final class ImageMaps implements Listener {
    static final int PX = 128;

    private final SmpPolish plugin;
    private final File dir, logFile;
    private final ExecutorService pool = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "smp-image");
        t.setDaemon(true);
        return t;
    });
    private final Map<Integer, byte[]> pixels = new ConcurrentHashMap<>();
    private final Map<Integer, Pixels> renderers = new ConcurrentHashMap<>();
    private final Map<Integer, Animation> animations = new ConcurrentHashMap<>();
    // animated pictures on walls: vanilla resends an item frame's map only every 10 ticks (2 frames a second), so each
    // frame change is pushed to the players near it ourselves, like last year's ImageFrame plugin did
    static final double WATCH_RANGE = 48;
    // (since 12-27 only for clients that don't play the picture themselves: PictureNet)
    private final Map<UUID, Set<PictureNet.Picture>> watched = new java.util.HashMap<>();   // player -> moving pictures near them
    private final PictureNet net;
    private final Map<Integer, Integer> pushes = new ConcurrentHashMap<>();       // test hook: frame changes sent

    /** An animated map: one 128² palette frame per step, shown for its delay (ms), looping. */
    record Animation(byte[][] frames, int[] delays) {
        byte[] write() {
            java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(4 + 4 * delays.length + frames.length * PX * PX);
            b.putInt(frames.length);
            for (int d : delays) b.putInt(d);
            for (byte[] f : frames) b.put(f);
            return b.array();
        }

        static Animation read(byte[] data) {
            java.nio.ByteBuffer b = java.nio.ByteBuffer.wrap(data);
            int n = b.getInt();
            if (n < 1 || n > 1024 || data.length != 4 + 4 * n + n * PX * PX) throw new IllegalArgumentException("bad .anim");
            int[] d = new int[n];
            for (int i = 0; i < n; i++) d[i] = b.getInt();
            byte[][] f = new byte[n][PX * PX];
            for (byte[] fr : f) b.get(fr);
            return new Animation(f, d);
        }
    }
    private final Map<UUID, Long> lastUse = new ConcurrentHashMap<>();
    private final Set<UUID> inFlight = ConcurrentHashMap.newKeySet();
    private final YamlConfiguration log;
    private int[] palette;

    ImageMaps(SmpPolish plugin) {
        this.plugin = plugin;
        this.net = new PictureNet(plugin);
        this.dir = new File(plugin.getDataFolder(), "images");
        this.logFile = new File(plugin.getDataFolder(), "images.yml");
        this.log = logFile.isFile() ? YamlConfiguration.loadConfiguration(logFile) : new YamlConfiguration();
        dir.mkdirs();
        File[] files = dir.listFiles((d, n) -> n.endsWith(".bin"));
        if (files != null)
            for (File f : files) {
                try {
                    byte[] b = Files.readAllBytes(f.toPath());
                    if (b.length == PX * PX) pixels.put(Integer.parseInt(f.getName().replace(".bin", "")), b);
                } catch (IOException | NumberFormatException e) {
                    plugin.getLogger().log(Level.WARNING, "image: could not read " + f, e);
                }
            }
        File[] anims = dir.listFiles((d, n) -> n.endsWith(".anim"));
        if (anims != null)
            for (File f : anims) {
                try {
                    Animation a = Animation.read(Files.readAllBytes(f.toPath()));
                    int id = Integer.parseInt(f.getName().replace(".anim", ""));
                    animations.put(id, a);
                    pixels.putIfAbsent(id, a.frames[0]);
                } catch (IOException | RuntimeException e) {
                    plugin.getLogger().log(Level.WARNING, "image: could not read " + f, e);
                }
            }
        // maps already loaded (e.g. after /reload) get their renderer now; later ones via MapInitializeEvent
        for (int id : pixels.keySet()) {
            @SuppressWarnings("deprecation") MapView v = Bukkit.getMap(id);
            if (v != null) attach(v);
        }
        Bukkit.getScheduler().runTaskTimer(plugin, this::findWatched, 20, 20);
        Bukkit.getScheduler().runTaskTimer(plugin, this::pushFrames, 1, 1);
        plugin.testHooks().state("images", a -> {
            List<Map<String, Object>> out = new ArrayList<>();
            for (String k : keys()) {
                ConfigurationSection s = log.getConfigurationSection("images." + k);
                Map<String, Object> m = new LinkedHashMap<>(s.getValues(false));
                m.put("n", Integer.parseInt(k));
                out.add(m);
            }
            return Map.of("images", out, "inFlight", inFlight.size());
        });
        plugin.testHooks().state("image-map", a -> {
            int id;
            try {
                id = Integer.parseInt(a == null ? "" : a.strip());
            } catch (NumberFormatException e) {
                return Map.of("error", "state image-map <mapId>");
            }
            byte[] px = pixels.get(id);
            if (px == null) return Map.of("error", "no pixels for map " + id);
            Map<Integer, Integer> hist = new java.util.HashMap<>();
            for (byte b : px) hist.merge(b & 0xff, 1, Integer::sum);
            int top = hist.entrySet().stream().max(Map.Entry.comparingByValue()).get().getKey();
            return Map.of("distinct", hist.size(), "top", top, "topCount", hist.get(top), "first", px[0] & 0xff,
                    "renderer", renderers.containsKey(id));
        });
        plugin.testHooks().state("image-anim", a -> {      // "<mapId>": frames, delays, the frame shown now
            int id = Integer.parseInt(a == null ? "-1" : a.strip());
            Animation an = animations.get(id);
            if (an == null) return Map.of("error", "no animation for map " + id);
            Pixels pr = renderers.get(id);
            java.util.Set<Integer> distinct = new java.util.HashSet<>();
            for (byte[] f : an.frames()) distinct.add(java.util.Arrays.hashCode(f));
            return Map.of("frames", an.frames().length, "delays", an.delays(), "distinctFrames", distinct.size(),
                    "shown", pr == null ? -1 : pr.lastFrame, "renderer", pr != null, "pushes", pushes.getOrDefault(id, 0));
        });
        plugin.testHooks().state("image-color", a -> {   // the palette index a colour maps to: "r g b"
            String[] p = a == null ? new String[0] : a.strip().split("\\s+");
            if (p.length != 3) return Map.of("error", "state image-color <r> <g> <b>");
            return Map.of("index", Dither.nearest(palette(), Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2])));
        });
        plugin.testHooks().state("image-frames", a -> {   // "<world> x1 y1 z1 x2 y2 z2": item frames in the box
            String[] p = a == null ? new String[0] : a.strip().split("\\s+");
            World world = p.length == 7 ? Bukkit.getWorld(p[0]) : null;
            if (world == null) return Map.of("error", "state image-frames <world> x1 y1 z1 x2 y2 z2");
            int[] c = new int[6];
            for (int i = 0; i < 6; i++) c[i] = Integer.parseInt(p[i + 1]);
            BoundingBox box = new BoundingBox(c[0], c[1], c[2], c[3] + 1, c[4] + 1, c[5] + 1);
            List<Map<String, Object>> out = new ArrayList<>();
            for (var e : world.getNearbyEntities(box, e -> e instanceof ItemFrame)) {
                ItemFrame f = (ItemFrame) e;
                ItemStack it = f.getItem();
                int map = it.getItemMeta() instanceof MapMeta mm && mm.hasMapView() ? mm.getMapView().getId() : -1;
                out.add(Map.of("x", f.getLocation().getBlockX(), "y", f.getLocation().getBlockY(),
                        "z", f.getLocation().getBlockZ(), "facing", f.getFacing().name(), "glow", f instanceof GlowItemFrame,
                        "item", it.getType().getKey().getKey(), "map", map, "visible", f.isVisible()));
            }
            return Map.of("frames", out);
        });
        plugin.testHooks().reset("images", () -> {
            lastUse.clear();
            inFlight.clear();
        });
    }

    void shutdown() {
        pool.shutdownNow();
        net.shutdown();
    }

    /** index → ARGB for every map colour (alpha 0 = unusable). Built once, on first use. */
    @SuppressWarnings("deprecation")
    private synchronized int[] palette() {
        if (palette != null) return palette;
        int[] p = new int[256];
        for (int i = 0; i < 256; i++) {
            try {
                java.awt.Color c = MapPalette.getColor((byte) i);
                p[i] = c.getAlpha() < 255 ? 0 : 0xff000000 | (c.getRGB() & 0xffffff);
            } catch (RuntimeException e) {
                p[i] = 0;
            }
        }
        palette = p;
        return p;
    }

    // ------------------------------------------------------------------ /image
    LiteralCommandNode<CommandSourceStack> node() {
        return Commands.literal("image")
                .requires(s -> s.getSender().hasPermission("smppolish.image") && s.getExecutor() instanceof Player)
                .executes(c -> {
                    plugin.messenger().send((Player) c.getSource().getExecutor(), "image-usage", Messenger.Channel.CHAT);
                    return SINGLE_SUCCESS;
                })
                .then(Commands.argument("url and size", StringArgumentType.greedyString())
                        .suggests((c, b) -> {
                            String[] parts = b.getRemaining().split(" ", -1);
                            if (parts.length == 2) {
                                String rest = b.getRemaining().substring(0, b.getRemaining().lastIndexOf(' ') + 1);
                                for (String s : List.of("auto", "1 1", "2 2", "3 2", "4 3", "4 4"))
                                    if (s.startsWith(parts[1])) b.suggest(rest + s);
                            }
                            return b.buildFuture();
                        })
                        .executes(c -> start((Player) c.getSource().getExecutor(), StringArgumentType.getString(c, "url and size"))))
                .build();
    }

    private void say(Player p, String key, net.kyori.adventure.text.minimessage.tag.resolver.TagResolver... v) {
        plugin.messenger().send(p, key, Messenger.Channel.CHAT, v);
    }

    private int max() {
        return Math.max(1, Math.min(8, plugin.settings().merged().getInt("image.max-size")));
    }

    /** A wall to hang on: the looked-at solid block and its side facing the player. */
    record Wall(World world, int x, int y, int z, BlockFace face) {
        Block block() {
            return world.getBlockAt(x, y, z);
        }
    }

    private Wall wall(Player p) {
        Block b = p.getTargetBlockExact(6);
        BlockFace f = p.getTargetBlockFace(6);
        if (b == null || f == null || !b.getType().isSolid()) return null;
        if (f != BlockFace.NORTH && f != BlockFace.SOUTH && f != BlockFace.EAST && f != BlockFace.WEST) return null;
        return new Wall(b.getWorld(), b.getX(), b.getY(), b.getZ(), f);
    }

    /** The viewer's right, looking at a wall whose outward side is {@code face}. */
    static BlockFace rightOf(BlockFace face) {
        return switch (face) {
            case NORTH -> BlockFace.WEST;
            case SOUTH -> BlockFace.EAST;
            case EAST -> BlockFace.NORTH;
            default -> BlockFace.SOUTH;
        };
    }

    /** The spot in front of each tile, row-major from the top-left; null if any spot can't take a frame. */
    private List<Block> spots(Wall w, int cols, int rows) {
        List<Block> out = new ArrayList<>();
        BlockFace right = rightOf(w.face());
        for (int j = 0; j < rows; j++)
            for (int i = 0; i < cols; i++) {
                Block back = w.block().getRelative(right, i).getRelative(BlockFace.DOWN, j);
                Block spot = back.getRelative(w.face());
                if (!back.getType().isSolid() || !spot.getType().isAir()) return null;
                if (!w.world().getNearbyEntities(BoundingBox.of(spot), e -> e instanceof Hanging).isEmpty()) return null;
                out.add(spot);
            }
        return out;
    }

    private static int count(PlayerInventory inv, Material m) {
        int n = 0;
        for (ItemStack it : inv.getStorageContents()) if (it != null && it.getType() == m) n += it.getAmount();
        ItemStack off = inv.getItemInOffHand();
        if (off.getType() == m) n += off.getAmount();
        return n;
    }

    private static boolean free(Player p) {
        return p.getGameMode() == GameMode.CREATIVE;
    }

    /** True if the player holds n empty maps and n frames (any mix of normal/glow). */
    private static boolean has(Player p, int n) {
        if (free(p)) return true;
        PlayerInventory inv = p.getInventory();
        return count(inv, Material.MAP) >= n && count(inv, Material.ITEM_FRAME) + count(inv, Material.GLOW_ITEM_FRAME) >= n;
    }

    private int start(Player p, String args) {
        if (!plugin.settings().on("image.enabled") || !plugin.settings().play(p.getWorld())) {
            say(p, "image-off");
            return 0;
        }
        int max = max();
        ImageFit.Request req = ImageFit.parse(args, max);
        if (req == null) {
            say(p, "image-usage");
            return 0;
        }
        ImageSafety.Target target;
        try {
            target = ImageSafety.parse(req.url(), plugin.testHooks().active());
        } catch (ImageSafety.Refused r) {
            say(p, r.key);
            log(p, req.url(), "refused " + r.key);
            return 0;
        }
        long cd = plugin.settings().merged().getLong("image.cooldown-seconds") * 1000L;
        long left = lastUse.getOrDefault(p.getUniqueId(), Long.MIN_VALUE / 2) + cd - plugin.clock().millis();
        if (left > 0) {
            say(p, "image-cooldown", Placeholder.unparsed("seconds", Long.toString(left / 1000 + 1)));
            return 0;
        }
        if (inFlight.contains(p.getUniqueId()) || inFlight.size() >= 2) {
            say(p, "image-busy");
            return 0;
        }
        Wall w = wall(p);
        if (w == null) {
            say(p, "image-no-wall");
            return 0;
        }
        int need = req.auto() ? 1 : req.w() * req.h();
        if (!req.auto() && spots(w, req.w(), req.h()) == null) {
            say(p, "image-blocked", Placeholder.unparsed("size", req.w() + "×" + req.h()));
            return 0;
        }
        if (!has(p, need)) {
            say(p, "image-need", Placeholder.unparsed("n", Integer.toString(need)));
            return 0;
        }
        lastUse.put(p.getUniqueId(), plugin.clock().millis());
        inFlight.add(p.getUniqueId());
        say(p, "image-working");
        UUID who = p.getUniqueId();
        int[] pal = palette();
        pool.submit(() -> {
            Result r;
            try {
                r = prepare(target, req, max, pal);
            } catch (ImageSafety.Refused e) {
                r = new Result(null, null, 0, 0, e.key);
            } catch (Throwable e) {
                plugin.getLogger().log(Level.INFO, "image: fetch failed for " + req.url() + ": " + e);
                r = new Result(null, null, 0, 0, "image-fetch-failed");
            }
            Result done = r;
            Bukkit.getScheduler().runTask(plugin, () -> finish(who, req, w, done));
        });
        return SINGLE_SUCCESS;
    }

    /** frames[f][tile]: one frame for a still picture; delays null then. */
    record Result(byte[][][] frames, int[] delays, int cols, int rows, String error) {
        byte[][] tiles() {
            return frames == null ? null : frames[0];
        }
    }

    /** A decoded picture: one frame (still) or several with delays in ms (animated GIF). */
    record Decoded(List<BufferedImage> frames, int[] delays) {
        BufferedImage first() {
            return frames.get(0);
        }
    }

    // ------------------------------------------------------------------ off the main thread
    private Result prepare(ImageSafety.Target t, ImageFit.Request req, int max, int[] pal) throws Exception {
        byte[] body = fetch(t, plugin.settings().merged().getInt("image.max-redirects"));
        Decoded dec = decode(body);
        BufferedImage img = dec.first();
        boolean animated = dec.frames().size() > 1;
        int limit = animated ? Math.min(max, Math.max(1, plugin.settings().merged().getInt("image.animated-max-size"))) : max;
        int cols = req.w(), rows = req.h();
        if (req.auto()) {
            int[] g = ImageFit.auto(img.getWidth(), img.getHeight(), limit);
            cols = g[0];
            rows = g[1];
        } else if (animated && (cols > limit || rows > limit)) {
            throw new ImageSafety.Refused("image-anim-too-big");
        }
        int[] crop = ImageFit.cover(img.getWidth(), img.getHeight(), cols, rows);
        byte[][][] frames = new byte[dec.frames().size()][][];
        for (int f = 0; f < frames.length; f++) frames[f] = tiles(dec.frames().get(f), crop, cols, rows, pal);
        return new Result(frames, animated ? dec.delays() : null, cols, rows, null);
    }

    /** One picture → its w×h tiles (cropped to fill, area-averaged, dithered as one image, cut into 128²). */
    private static byte[][] tiles(BufferedImage img, int[] crop, int cols, int rows, int[] pal) {
        BufferedImage part = img.getSubimage(crop[0], crop[1], crop[2], crop[3]);
        int W = cols * PX, H = rows * PX;
        Image scaled = part.getScaledInstance(W, H, Image.SCALE_AREA_AVERAGING);
        BufferedImage out = new BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = out.createGraphics();
        g2.drawImage(scaled, 0, 0, null);
        g2.dispose();
        int[] argb = out.getRGB(0, 0, W, H, null, 0, W);
        byte[] all = Dither.toPalette(argb, W, H, pal);
        byte[][] tiles = new byte[cols * rows][PX * PX];
        for (int j = 0; j < rows; j++)
            for (int i = 0; i < cols; i++)
                for (int y = 0; y < PX; y++)
                    System.arraycopy(all, (j * PX + y) * W + i * PX, tiles[j * cols + i], y * PX, PX);
        return tiles;
    }

    private byte[] fetch(ImageSafety.Target t, int redirectsLeft) throws Exception {
        boolean test = plugin.testHooks().active() && t.scheme().equals("http");
        InetAddress[] all = InetAddress.getAllByName(t.host());
        for (InetAddress a : all)
            if (!test && !ImageSafety.isPublic(a)) throw new ImageSafety.Refused("image-blocked-host");
        if (test && !all[0].isLoopbackAddress()) throw new ImageSafety.Refused("image-blocked-host");
        int timeout = plugin.settings().merged().getInt("image.timeout-seconds") * 1000;
        int maxBytes = plugin.settings().merged().getInt("image.max-bytes");
        HttpLite.Response res;
        try (Socket raw = new Socket()) {
            // whole-request deadline, on top of the per-read timeout (a slow drip can't hold a worker forever)
            var killer = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread th = new Thread(r, "smp-image-deadline");
                th.setDaemon(true);
                return th;
            });
            killer.schedule(() -> {
                try {
                    raw.close();
                } catch (IOException ignored) {
                    // closing
                }
            }, timeout * 2L, TimeUnit.MILLISECONDS);
            try {
                raw.connect(new InetSocketAddress(all[0], t.port()), timeout);
                raw.setSoTimeout(timeout);
                Socket s = raw;
                if (t.scheme().equals("https")) {
                    SSLSocket ssl = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault()).createSocket(raw, t.host(), t.port(), true);
                    SSLParameters prm = ssl.getSSLParameters();
                    prm.setEndpointIdentificationAlgorithm("HTTPS");
                    if (!t.host().matches("[0-9.]+") && !t.host().contains(":")) prm.setServerNames(List.of(new SNIHostName(t.host())));
                    ssl.setSSLParameters(prm);
                    ssl.startHandshake();
                    s = ssl;
                }
                HttpLite.writeGet(s.getOutputStream(), t.host(), t.port(), t.pathAndQuery(),
                        t.port() == (t.scheme().equals("https") ? 443 : 80));
                res = HttpLite.read(s.getInputStream(), maxBytes);
            } catch (HttpLite.TooBig e) {
                throw new ImageSafety.Refused("image-too-big");
            } finally {
                killer.shutdownNow();
            }
        }
        if (res.status() >= 300 && res.status() < 400 && res.header("location") != null) {
            if (redirectsLeft <= 0) throw new ImageSafety.Refused("image-fetch-failed");
            String next = new URI(t.scheme(), null, t.host(), t.port(), "/", null, null).resolve(
                    new URI(t.pathAndQuery())).resolve(res.header("location").strip()).toString();
            return fetch(ImageSafety.parse(next, plugin.testHooks().active()), redirectsLeft - 1);
        }
        if (res.status() != 200) throw new ImageSafety.Refused("image-fetch-failed");
        return res.body();
    }

    private Decoded decode(byte[] body) throws Exception {
        long maxPixels = plugin.settings().merged().getLong("image.max-pixels");
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(body))) {
            Iterator<ImageReader> it = in == null ? null : ImageIO.getImageReaders(in);
            if (it == null || !it.hasNext()) throw new ImageSafety.Refused("image-not-image");
            ImageReader r = it.next();
            try {
                r.setInput(in, false, false);
                long w = r.getWidth(0), h = r.getHeight(0);   // header only: no decompression bomb
                if (w <= 0 || h <= 0 || w * h > maxPixels) throw new ImageSafety.Refused("image-too-big");
                boolean gif = "gif".equalsIgnoreCase(r.getFormatName());
                if (gif && plugin.settings().on("image.animated")) {
                    Decoded d = gifFrames(r, maxPixels);
                    if (d != null) return d;
                }
                BufferedImage img = r.read(0);
                if (img == null) throw new ImageSafety.Refused("image-not-image");
                return new Decoded(List.of(img), null);
            } catch (IOException e) {
                throw new ImageSafety.Refused("image-not-image");
            } finally {
                r.dispose();
            }
        }
    }

    /**
     * Every frame of an animated GIF, composited onto the logical screen with the GIF disposal rules (none/keep,
     * restore to background, restore to previous); null for a single-frame GIF. Caps: image.max-frames (thinned
     * evenly, same loop length) and image.min-frame-ms (faster frames are merged), so a picture can't flood players.
     */
    private Decoded gifFrames(ImageReader r, long maxPixels) throws IOException, ImageSafety.Refused {
        int n = r.getNumImages(true);
        if (n <= 1) return null;
        if (n > 500) throw new ImageSafety.Refused("image-too-big");
        // moving pictures show at most 256² per map grid: their canvas is capped far below a still's
        long animMax = Math.min(maxPixels, plugin.settings().merged().getLong("image.animated-max-pixels"));
        int sw = r.getWidth(0), sh = r.getHeight(0);
        javax.imageio.metadata.IIOMetadata sm = r.getStreamMetadata();
        if (sm != null) {
            org.w3c.dom.Node lsd = child(sm.getAsTree("javax_imageio_gif_stream_1.0"), "LogicalScreenDescriptor");
            if (lsd != null) {
                sw = Math.max(sw, attrInt(lsd, "logicalScreenWidth", sw));
                sh = Math.max(sh, attrInt(lsd, "logicalScreenHeight", sh));
            }
        }
        if ((long) sw * sh > animMax) throw new ImageSafety.Refused("image-anim-pixels");
        // pass 1, headers only (no pixel is decoded): every frame's box, delay and disposal; refuse oversized frames
        int[] centis = new int[n], fx = new int[n], fy = new int[n];
        String[] disposal = new String[n];
        for (int i = 0; i < n; i++) {
            long fw = r.getWidth(i), fh = r.getHeight(i);
            if (fw <= 0 || fh <= 0 || fw * fh > animMax) throw new ImageSafety.Refused("image-anim-pixels");
            org.w3c.dom.Node root = r.getImageMetadata(i).getAsTree("javax_imageio_gif_image_1.0");
            org.w3c.dom.Node desc = child(root, "ImageDescriptor"), gce = child(root, "GraphicControlExtension");
            fx[i] = desc == null ? 0 : attrInt(desc, "imageLeftPosition", 0);
            fy[i] = desc == null ? 0 : attrInt(desc, "imageTopPosition", 0);
            disposal[i] = gce == null ? "none" : gce.getAttributes().getNamedItem("disposalMethod").getNodeValue();
            centis[i] = gce == null ? 10 : attrInt(gce, "delayTime", 10);
        }
        int minMs = Math.max(20, plugin.settings().merged().getInt("image.min-frame-ms"));
        Anim.Thinned fast = Anim.atLeast(Anim.delays(centis, 20), minMs);
        Anim.Thinned thin = Anim.thin(fast.delays(), Math.max(2, plugin.settings().merged().getInt("image.max-frames")));
        if (thin.keep().length < 2) return null;
        java.util.Set<Integer> keep = new java.util.HashSet<>();
        for (int k : thin.keep()) keep.add(fast.keep()[k]);
        // pass 2: composite in order; only the kept frames are copied (memory: canvas + ≤ max-frames small copies)
        List<BufferedImage> kept = new ArrayList<>();
        BufferedImage canvas = new BufferedImage(sw, sh, BufferedImage.TYPE_INT_ARGB);
        for (int i = 0; i < n; i++) {
            BufferedImage fr = r.read(i);
            BufferedImage before = "restoreToPrevious".equals(disposal[i]) ? copy(canvas) : null;
            Graphics2D g = canvas.createGraphics();
            g.drawImage(fr, fx[i], fy[i], null);
            g.dispose();
            if (keep.contains(i)) kept.add(copy(canvas));
            if ("restoreToBackgroundColor".equals(disposal[i])) {
                Graphics2D c = canvas.createGraphics();
                c.setComposite(java.awt.AlphaComposite.Clear);
                c.fillRect(fx[i], fy[i], fr.getWidth(), fr.getHeight());
                c.dispose();
            } else if (before != null) canvas = before;
        }
        return new Decoded(kept, thin.delays());
    }

    private static org.w3c.dom.Node child(org.w3c.dom.Node n, String name) {
        for (org.w3c.dom.Node c = n.getFirstChild(); c != null; c = c.getNextSibling()) if (name.equals(c.getNodeName())) return c;
        return null;
    }

    private static int attrInt(org.w3c.dom.Node n, String attr, int def) {
        org.w3c.dom.Node a = n.getAttributes().getNamedItem(attr);
        try {
            return a == null ? def : Integer.parseInt(a.getNodeValue());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static BufferedImage copy(BufferedImage src) {
        BufferedImage c = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = c.createGraphics();
        g.drawImage(src, 0, 0, null);
        g.dispose();
        return c;
    }

    // ------------------------------------------------------------------ back on the main thread
    private void finish(UUID who, ImageFit.Request req, Wall w, Result r) {
        inFlight.remove(who);
        Player p = Bukkit.getPlayer(who);
        if (p == null) return;
        if (r.error() != null) {
            say(p, r.error());
            log(p, req.url(), "failed " + r.error());
            return;
        }
        int n = r.cols() * r.rows();
        List<Block> spots = spots(w, r.cols(), r.rows());
        if (spots == null || !w.world().equals(p.getWorld())) {
            say(p, "image-blocked", Placeholder.unparsed("size", r.cols() + "×" + r.rows()));
            log(p, req.url(), "failed blocked");
            return;
        }
        if (!has(p, n)) {
            say(p, "image-need", Placeholder.unparsed("n", Integer.toString(n)));
            log(p, req.url(), "failed resources");
            return;
        }
        // pay: maps, then frames (normal first, then glow); remember which frame kinds were paid
        List<Boolean> glow = new ArrayList<>();
        if (free(p)) {
            for (int i = 0; i < n; i++) glow.add(false);
        } else {
            PlayerInventory inv = p.getInventory();
            take(inv, Material.MAP, n);
            int normal = Math.min(n, count(inv, Material.ITEM_FRAME));
            take(inv, Material.ITEM_FRAME, normal);
            take(inv, Material.GLOW_ITEM_FRAME, n - normal);
            for (int i = 0; i < n; i++) glow.add(i >= normal);
        }
        List<Integer> ids = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            MapView view = Bukkit.createMap(w.world());
            view.setScale(MapView.Scale.CLOSEST);
            view.setTrackingPosition(false);
            view.setUnlimitedTracking(false);
            view.setLocked(true);
            int id = view.getId();
            if (r.delays() == null) store(id, r.tiles()[i]);
            else {
                byte[][] perMap = new byte[r.frames().length][];
                for (int f = 0; f < perMap.length; f++) perMap[f] = r.frames()[f][i];
                storeAnimation(id, new Animation(perMap, r.delays()));
            }
            attach(view);
            ids.add(id);
            ItemStack map = new ItemStack(Material.FILLED_MAP);
            MapMeta meta = (MapMeta) map.getItemMeta();
            meta.setMapView(view);
            map.setItemMeta(meta);
            Block spot = spots.get(i);
            Class<? extends ItemFrame> kind = glow.get(i) ? GlowItemFrame.class : ItemFrame.class;
            try {
                w.world().spawn(spot.getLocation(), kind, f -> {
                    f.setFacingDirection(w.face(), true);
                    f.setItem(map, false);
                });
            } catch (IllegalArgumentException e) {
                // a spot turned out unusable after all: hand the pieces back rather than lose them
                giveOrDrop(p, map);
                giveOrDrop(p, new ItemStack(glow.get(i) ? Material.GLOW_ITEM_FRAME : Material.ITEM_FRAME));
            }
        }
        int no = record(p, req.url(), w, r.cols(), r.rows(), ids);
        pictures.clear();                                  // its tiles belong together from here on
        p.playSound(p.getLocation(), Sound.ENTITY_ITEM_FRAME_ADD_ITEM, 0.8f, 1.0f);
        say(p, "image-done", Placeholder.unparsed("size", r.cols() + "×" + r.rows()));
        plugin.testHooks().log("SMPIMAGE", Map.of("event", "placed", "player", p.getName(), "n", no, "maps", ids,
                "cols", r.cols(), "rows", r.rows(), "frames", r.frames().length));
    }

    private static void take(PlayerInventory inv, Material m, int n) {
        if (n <= 0) return;
        ItemStack off = inv.getItemInOffHand();
        // storage first (removeItem doesn't look at the off hand), then the off hand
        Map<Integer, ItemStack> left = inv.removeItem(new ItemStack(m, n));
        int rest = left.values().stream().mapToInt(ItemStack::getAmount).sum();
        if (rest > 0 && off.getType() == m) {
            off.setAmount(off.getAmount() - rest);
            inv.setItemInOffHand(off.getAmount() <= 0 ? null : off);
        }
    }

    private static void giveOrDrop(Player p, ItemStack it) {
        for (ItemStack left : p.getInventory().addItem(it).values())
            p.getWorld().dropItem(p.getLocation(), left, (Item i) -> i.setOwner(p.getUniqueId()));
    }

    /**
     * Season 0: store a ready 128×128 picture under an EXISTING map id (last year's ImageFrame pictures keep their old
     * ids on the museum server). Dithered like /image; the renderer attaches now or when the map loads.
     */
    void importTile(int mapId, BufferedImage tile) {
        int[] argb = tile.getRGB(0, 0, PX, PX, null, 0, PX);
        store(mapId, Dither.toPalette(argb, PX, PX, palette()));
        @SuppressWarnings("deprecation") MapView v = Bukkit.getMap(mapId);
        if (v != null) attach(v);
    }

    /** Season 0: an animated picture (last year's ImageFrame GIFs) under an existing map id. */
    void importAnimation(int mapId, List<BufferedImage> frames, int[] delays) {
        byte[][] px = new byte[frames.size()][];
        for (int i = 0; i < px.length; i++)
            px[i] = Dither.toPalette(frames.get(i).getRGB(0, 0, PX, PX, null, 0, PX), PX, PX, palette());
        storeAnimation(mapId, new Animation(px, delays));
        @SuppressWarnings("deprecation") MapView v = Bukkit.getMap(mapId);
        if (v != null) attach(v);
    }

    boolean hasAnimation(int mapId) {
        return animations.containsKey(mapId);
    }

    boolean hasPixels(int mapId) {
        return pixels.containsKey(mapId);
    }

    // ------------------------------------------------------------------ pixels + renderer
    final class Pixels extends MapRenderer {
        volatile byte[] px;
        volatile Animation anim;        // null = a still picture
        volatile boolean drawn;
        volatile int lastFrame = -1;

        Pixels(byte[] px, Animation anim) {
            super(false);
            this.px = px;
            this.anim = anim;
        }

        @Override
        @SuppressWarnings("deprecation")
        public void render(MapView view, MapCanvas canvas, Player player) {
            Animation a = anim;
            byte[] p;
            // a client that plays the picture itself needs no new frames: the canvas stays as it is, so vanilla's own
            // resend every 10 ticks has nothing to send either
            if (a != null && drawn && player != null && plays(player, view.getId())) return;
            if (a != null) {
                // the wall clock, so every tile of a picture (and every viewer) shows the same frame
                int f = Anim.frameAt(a.delays(), System.currentTimeMillis());
                if (f == lastFrame && drawn) return;
                lastFrame = f;
                p = a.frames()[f];
            } else {
                if (drawn) return;
                p = px;
            }
            for (int y = 0; y < PX; y++)
                for (int x = 0; x < PX; x++) canvas.setPixel(x, y, p[y * PX + x]);
            drawn = true;
        }
    }

    // ------------------------------------------------------------------ moving pictures
    /** Tiles that belong together and aren't in images.yml (Season 0's old multi-map pictures): map id → all its ids. */
    private final Map<Integer, List<Integer>> groups = new ConcurrentHashMap<>();
    private final Map<Integer, PictureNet.Picture> pictures = new java.util.HashMap<>();   // map id → its picture (cache)

    void group(List<Integer> ids) {
        for (int id : ids) groups.put(id, List.copyOf(ids));
        pictures.clear();
    }

    /** The moving picture this map is a tile of: all its tiles when they move in step, else just this one. */
    private PictureNet.Picture picture(int id) {
        PictureNet.Picture known = pictures.get(id);
        if (known != null) return known;
        Animation own = animations.get(id);
        if (own == null) return null;
        List<Integer> ids = groups.containsKey(id) ? groups.get(id) : pictureMaps(id);
        for (int i : ids) {
            Animation a = animations.get(i);
            if (a == null || !java.util.Arrays.equals(a.delays(), own.delays())) ids = List.of();
            if (ids.isEmpty()) break;
        }
        if (!ids.contains(id) || ids.size() > 100) ids = List.of(id);
        PictureNet.Picture pic = new PictureNet.Picture(ids.stream().mapToInt(Integer::intValue).toArray(),
                ids.stream().map(animations::get).toArray(Animation[]::new));
        for (int i : ids) pictures.put(i, pic);
        return pic;
    }

    private boolean plays(Player p, int mapId) {
        PictureNet.Picture pic = picture(mapId);
        return pic != null && net.plays(p, pic.key());
    }

    /** Once a second: which moving pictures hang (in item frames) near each player, or are in their hands. */
    private void findWatched() {
        watched.clear();
        net.tidy();
        for (Player p : Bukkit.getOnlinePlayers()) {
            Map<PictureNet.Picture, Double> near = new LinkedHashMap<>();
            if (!animations.isEmpty()) {
                for (var e : p.getNearbyEntities(WATCH_RANGE, WATCH_RANGE, WATCH_RANGE))
                    if (e instanceof ItemFrame f) watch(near, f.getItem(), f.getLocation().distance(p.getLocation()));
                watch(near, p.getInventory().getItemInMainHand(), 0);
                watch(near, p.getInventory().getItemInOffHand(), 0);
            }
            net.look(p, near);                          // also with nothing near: what the client holds ages there
            if (!near.isEmpty()) watched.put(p.getUniqueId(), Set.copyOf(near.keySet()));
        }
    }

    private void watch(Map<PictureNet.Picture, Double> near, ItemStack it, double distance) {
        if (it.getType() != Material.FILLED_MAP || !(it.getItemMeta() instanceof MapMeta m) || !m.hasMapView() || m.getMapView() == null) return;
        PictureNet.Picture pic = picture(m.getMapView().getId());
        if (pic != null) near.merge(pic, distance, Math::min);
    }

    /** One player's allowance for pushed frames, and the frame each picture was last pushed at. */
    private static final class Pushed {
        double tokens;
        final Map<Integer, Integer> frame = new java.util.HashMap<>();
        final Map<Integer, Long> at = new java.util.HashMap<>();
    }

    private final Map<UUID, Pushed> pushed = new java.util.HashMap<>();

    /**
     * Every tick, for players whose client doesn't play a picture itself (PictureNet: not all there yet, no room, or an
     * old client): its frame just changed → its tiles are sent. The budget per player (review REG-7) is spent on whole
     * pictures, whoever waited longest first: too little budget means fewer frames, evenly spaced, never a picture that
     * stops for half of every second or whose tiles show different frames (owner 2026-12-26; both measured).
     */
    @SuppressWarnings("deprecation")
    private void pushFrames() {
        net.pump();
        pushed.keySet().retainAll(watched.keySet());
        if (watched.isEmpty()) return;
        long now = System.currentTimeMillis();
        double budget = Math.max(1, plugin.settings().merged().getInt("image.max-map-frames-per-second", 20));
        for (var w : watched.entrySet()) {
            Player p = Bukkit.getPlayer(w.getKey());
            if (p == null) continue;
            Pushed u = pushed.computeIfAbsent(w.getKey(), k -> new Pushed());
            int biggest = 1;
            List<PictureNet.Picture> due = new ArrayList<>();
            for (PictureNet.Picture pic : w.getValue()) {
                if (net.plays(p, pic.key()) || !animations.containsKey(pic.key())) continue;
                biggest = Math.max(biggest, pic.maps().length);
                if (!Integer.valueOf(Anim.frameAt(pic.tiles()[0].delays(), now)).equals(u.frame.get(pic.key()))) due.add(pic);
            }
            u.tokens = Math.min(Math.max(biggest, budget / 4), u.tokens + budget / 20);
            due.sort(java.util.Comparator.comparingLong(pic -> u.at.getOrDefault(pic.key(), 0L)));
            for (PictureNet.Picture pic : due) {
                if (u.tokens < pic.maps().length) break;          // its turn comes first next time
                u.tokens -= pic.maps().length;
                u.frame.put(pic.key(), Anim.frameAt(pic.tiles()[0].delays(), now));
                u.at.put(pic.key(), now);
                for (int id : pic.maps()) {
                    MapView v = Bukkit.getMap(id);
                    if (v == null || !renderers.containsKey(id)) continue;
                    p.sendMap(v);
                    pushes.merge(id, 1, Integer::sum);
                }
            }
        }
    }

    /** The maps' content now, in full (the client had been showing its own frames). */
    @SuppressWarnings("deprecation")
    void resend(Player p, int[] ids) {
        for (int id : ids) {
            MapView v = Bukkit.getMap(id);
            if (v != null && renderers.containsKey(id)) p.sendMap(v);
        }
    }

    private void attach(MapView view) {
        byte[] px = pixels.get(view.getId());
        if (px == null) return;
        for (MapRenderer r : new ArrayList<>(view.getRenderers())) view.removeRenderer(r);
        Pixels pr = new Pixels(px, animations.get(view.getId()));
        renderers.put(view.getId(), pr);
        view.addRenderer(pr);
    }

    @EventHandler
    void onMapLoad(MapInitializeEvent e) {
        if (pixels.containsKey(e.getMap().getId())) attach(e.getMap());
    }

    private void storeAnimation(int id, Animation a) {
        store(id, a.frames()[0]);                       // the first frame doubles as the still copy (delete, list, hooks)
        animations.put(id, a);
        Pixels pr = renderers.get(id);
        if (pr != null) {
            pr.anim = a;
            pr.drawn = false;
        }
        pictures.clear();
        net.changed(id);
        write(new File(dir, id + ".anim"), a.write(), id);
    }

    private void write(File target, byte[] data, int id) {
        try {
            File tmp = new File(target.getPath() + ".tmp");
            Files.write(tmp.toPath(), data);
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            plugin.getLogger().log(Level.WARNING, "image: could not save map " + id, e);
        }
    }

    private void store(int id, byte[] px) {
        pixels.put(id, px);
        Pixels pr = renderers.get(id);
        if (pr != null) {
            pr.px = px;
            pr.drawn = false;
        }
        try {
            File tmp = new File(dir, id + ".bin.tmp");
            Files.write(tmp.toPath(), px);
            Files.move(tmp.toPath(), new File(dir, id + ".bin").toPath(), StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            plugin.getLogger().log(Level.WARNING, "image: could not save map " + id, e);
        }
    }

    // ------------------------------------------------------------------ log + admin
    /** The map ids of the /image picture this map belongs to, or empty (QoL batch 4 #20: a picture hides as a whole). */
    List<Integer> pictureMaps(int mapId) {
        for (String k : keys()) {
            List<Integer> ids = log.getIntegerList("images." + k + ".maps");
            if (ids.contains(mapId)) return List.copyOf(ids);
        }
        return List.of();
    }

    private List<String> keys() {
        ConfigurationSection s = log.getConfigurationSection("images");
        if (s == null) return List.of();
        List<String> k = new ArrayList<>(s.getKeys(false));
        k.sort(java.util.Comparator.comparingInt(Integer::parseInt));
        return k;
    }

    private void log(Player p, String url, String what) {
        plugin.getLogger().info("image: " + p.getName() + " " + what + " " + url);
    }

    private int record(Player p, String url, Wall w, int cols, int rows, List<Integer> ids) {
        List<String> k = keys();
        int no = k.isEmpty() ? 1 : Integer.parseInt(k.get(k.size() - 1)) + 1;
        String base = "images." + no + ".";
        log.set(base + "player", p.getName());
        log.set(base + "uuid", p.getUniqueId().toString());
        log.set(base + "url", url);
        log.set(base + "world", w.world().getName());
        log.set(base + "x", w.x());
        log.set(base + "y", w.y());
        log.set(base + "z", w.z());
        log.set(base + "size", cols + "x" + rows);
        log.set(base + "maps", ids);
        log.set(base + "at", Instant.ofEpochMilli(plugin.clock().millis()).toString());
        log.set(base + "deleted", false);
        saveLog();
        plugin.getLogger().info("image #" + no + ": " + p.getName() + " placed " + cols + "x" + rows + " at "
                + w.world().getName() + " " + w.x() + " " + w.y() + " " + w.z() + " maps " + ids + " from " + url);
        return no;
    }

    private void saveLog() {
        try {
            File tmp = new File(logFile.getPath() + ".tmp");
            log.save(tmp);
            Files.move(tmp.toPath(), logFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            plugin.getLogger().log(Level.WARNING, "image: could not save images.yml", e);
        }
    }

    /** Console/admin: /smppolish image list [count] · /smppolish image delete <n>. */
    LiteralArgumentBuilder<CommandSourceStack> adminNode() {
        return Commands.literal("image")
                .then(Commands.literal("list").executes(c -> list(c.getSource(), 10))
                        .then(Commands.argument("count", IntegerArgumentType.integer(1, 200))
                                .executes(c -> list(c.getSource(), IntegerArgumentType.getInteger(c, "count")))))
                .then(Commands.literal("delete").then(Commands.argument("n", IntegerArgumentType.integer(1))
                        .executes(c -> delete(c.getSource(), IntegerArgumentType.getInteger(c, "n")))));
    }

    private int list(CommandSourceStack src, int count) {
        List<String> k = keys();
        if (k.isEmpty()) src.getSender().sendMessage(Component.text("no images yet"));
        for (String key : k.subList(Math.max(0, k.size() - count), k.size())) {
            ConfigurationSection s = log.getConfigurationSection("images." + key);
            src.getSender().sendMessage(Component.text("#" + key + " " + s.getString("at") + " " + s.getString("player")
                    + " " + s.getString("size") + " " + s.getString("world") + " " + s.getInt("x") + " " + s.getInt("y")
                    + " " + s.getInt("z") + (s.getBoolean("deleted") ? " [deleted]" : "") + " " + s.getString("url")));
        }
        return SINGLE_SUCCESS;
    }

    private int delete(CommandSourceStack src, int no) {
        ConfigurationSection s = log.getConfigurationSection("images." + no);
        if (s == null) {
            src.getSender().sendMessage(Component.text("no image #" + no));
            return 0;
        }
        for (int id : s.getIntegerList("maps")) {                                // blank (transparent), map ids stay valid
            animations.remove(id);
            Pixels pr = renderers.get(id);
            if (pr != null) pr.anim = null;
            new File(dir, id + ".anim").delete();
            store(id, new byte[PX * PX]);
        }
        pictures.clear();
        for (int id : s.getIntegerList("maps")) net.changed(id);                 // after the blank is stored: it is sent at once
        s.set("deleted", true);
        saveLog();
        plugin.getLogger().info("image #" + no + " deleted by " + src.getSender().getName());
        plugin.testHooks().log("SMPIMAGE", Map.of("event", "deleted", "n", no));
        src.getSender().sendMessage(Component.text("image #" + no + " blanked (" + s.getIntegerList("maps").size() + " maps)"));
        return SINGLE_SUCCESS;
    }

    // ------------------------------------------------------------------ discovery
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onPickup(EntityPickupItemEvent e) {
        if (e.getEntity() instanceof Player p) maybeHint(p, e.getItem().getItemStack().getType());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onCraft(CraftItemEvent e) {
        if (e.getWhoClicked() instanceof Player p) maybeHint(p, e.getRecipe().getResult().getType());
    }

    private void maybeHint(Player p, Material m) {
        if (m != Material.MAP && m != Material.ITEM_FRAME && m != Material.GLOW_ITEM_FRAME) return;
        if (!plugin.settings().on("image.enabled") || !plugin.settings().play(p.getWorld())) return;
        plugin.hints().offer(p, "image");
    }
}
