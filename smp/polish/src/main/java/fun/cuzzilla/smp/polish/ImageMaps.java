package fun.cuzzilla.smp.polish;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.tree.LiteralCommandNode;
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
    private final Map<UUID, Long> lastUse = new ConcurrentHashMap<>();
    private final Set<UUID> inFlight = ConcurrentHashMap.newKeySet();
    private final YamlConfiguration log;
    private int[] palette;

    ImageMaps(SmpPolish plugin) {
        this.plugin = plugin;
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
        // maps already loaded (e.g. after /reload) get their renderer now; later ones via MapInitializeEvent
        for (int id : pixels.keySet()) {
            @SuppressWarnings("deprecation") MapView v = Bukkit.getMap(id);
            if (v != null) attach(v);
        }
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
                        "item", it.getType().getKey().getKey(), "map", map));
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
        if (!plugin.settings().on("image.enabled") || !plugin.settings().qol(p.getWorld())) {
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
                r = new Result(null, 0, 0, e.key);
            } catch (Throwable e) {
                plugin.getLogger().log(Level.INFO, "image: fetch failed for " + req.url() + ": " + e);
                r = new Result(null, 0, 0, "image-fetch-failed");
            }
            Result done = r;
            Bukkit.getScheduler().runTask(plugin, () -> finish(who, req, w, done));
        });
        return SINGLE_SUCCESS;
    }

    record Result(byte[][] tiles, int cols, int rows, String error) {}

    // ------------------------------------------------------------------ off the main thread
    private Result prepare(ImageSafety.Target t, ImageFit.Request req, int max, int[] pal) throws Exception {
        byte[] body = fetch(t, plugin.settings().merged().getInt("image.max-redirects"));
        BufferedImage img = decode(body);
        int cols = req.w(), rows = req.h();
        if (req.auto()) {
            int[] g = ImageFit.auto(img.getWidth(), img.getHeight(), max);
            cols = g[0];
            rows = g[1];
        }
        int[] crop = ImageFit.cover(img.getWidth(), img.getHeight(), cols, rows);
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
        return new Result(tiles, cols, rows, null);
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

    private BufferedImage decode(byte[] body) throws Exception {
        long maxPixels = plugin.settings().merged().getLong("image.max-pixels");
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(body))) {
            Iterator<ImageReader> it = in == null ? null : ImageIO.getImageReaders(in);
            if (it == null || !it.hasNext()) throw new ImageSafety.Refused("image-not-image");
            ImageReader r = it.next();
            try {
                r.setInput(in, true, true);
                long w = r.getWidth(0), h = r.getHeight(0);   // header only: no decompression bomb
                if (w <= 0 || h <= 0 || w * h > maxPixels) throw new ImageSafety.Refused("image-too-big");
                BufferedImage img = r.read(0);
                if (img == null) throw new ImageSafety.Refused("image-not-image");
                return img;
            } catch (IOException e) {
                throw new ImageSafety.Refused("image-not-image");
            } finally {
                r.dispose();
            }
        }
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
            store(id, r.tiles()[i]);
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
        p.playSound(p.getLocation(), Sound.ENTITY_ITEM_FRAME_ADD_ITEM, 0.8f, 1.0f);
        say(p, "image-done", Placeholder.unparsed("size", r.cols() + "×" + r.rows()));
        plugin.testHooks().log("SMPIMAGE", Map.of("event", "placed", "player", p.getName(), "n", no, "maps", ids,
                "cols", r.cols(), "rows", r.rows()));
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

    boolean hasPixels(int mapId) {
        return pixels.containsKey(mapId);
    }

    // ------------------------------------------------------------------ pixels + renderer
    static final class Pixels extends MapRenderer {
        volatile byte[] px;
        volatile boolean drawn;

        Pixels(byte[] px) {
            super(false);
            this.px = px;
        }

        @Override
        @SuppressWarnings("deprecation")
        public void render(MapView view, MapCanvas canvas, Player player) {
            if (drawn) return;
            byte[] p = px;
            for (int y = 0; y < PX; y++)
                for (int x = 0; x < PX; x++) canvas.setPixel(x, y, p[y * PX + x]);
            drawn = true;
        }
    }

    private void attach(MapView view) {
        byte[] px = pixels.get(view.getId());
        if (px == null) return;
        for (MapRenderer r : new ArrayList<>(view.getRenderers())) view.removeRenderer(r);
        Pixels pr = new Pixels(px);
        renderers.put(view.getId(), pr);
        view.addRenderer(pr);
    }

    @EventHandler
    void onMapLoad(MapInitializeEvent e) {
        if (pixels.containsKey(e.getMap().getId())) attach(e.getMap());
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
        for (int id : s.getIntegerList("maps")) store(id, new byte[PX * PX]);   // blank (transparent), map ids stay valid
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
        if (!plugin.settings().on("image.enabled") || !plugin.settings().qol(p.getWorld())) return;
        plugin.hints().offer(p, "image");
    }
}
