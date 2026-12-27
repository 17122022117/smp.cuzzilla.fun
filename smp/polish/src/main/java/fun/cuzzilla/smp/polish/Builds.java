package fun.cuzzilla.smp.polish;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.tree.LiteralCommandNode;
import fun.cuzzilla.smp.polish.core.schem.BlockBox;
import fun.cuzzilla.smp.polish.core.schem.BuildCells;
import fun.cuzzilla.smp.polish.core.schem.LitematicWriter;
import fun.cuzzilla.smp.polish.core.schem.PlotOwners;
import fun.cuzzilla.smp.polish.core.schem.SaveLine;
import fun.cuzzilla.smp.polish.core.schem.SavePost;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.ChunkSnapshot;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.scheduler.BukkitTask;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;

import static com.mojang.brigadier.Command.SINGLE_SUCCESS;

/**
 * Save your build (owner 2026-12-27, docs/PLOTWORLD-PLAN.md): two corners on your own plot, {@code /build save <name>},
 * and the blocks between them land in your Schematics list through the gateway's own upload checks. Blocks only: no
 * chest contents, no sign text. Exists only where something says who owns which plot ({@link #plots}); on every other
 * server the command isn't there at all.
 *
 * <p>The main thread only copies chunks (ChunkSnapshot), one per tick at most; reading the copies,
 * writing the file and sending it happen on one worker thread. Who the file belongs to is the player who ran the
 * command, never something typed.
 */
final class Builds implements Listener {
    /** For the test hook: what a copy costs in processor time, without the waiting for a free core. */
    private static final java.lang.management.ThreadMXBean CPU = java.lang.management.ManagementFactory.getThreadMXBean();
    /** Copies waiting for the worker: more would only pile up memory. */
    private static final int MAX_AHEAD = 16;
    private static final long CHUNK_WAIT_NS = Duration.ofSeconds(20).toNanos();
    private static final int NAME_MAX = 40;         // the gateway's NAME_MAX (it cuts and cleans the name itself)

    private record Corner(String world, int x, int y, int z) {}

    /** One save while it is read. Main thread, except {@code cells} and {@code index} (worker only) and the atomics. */
    private static final class Reading {
        final SaveLine.Order order;
        final int cx1, cz1, wide, chunks;
        final BuildCells cells;
        final Map<BlockData, Integer> index = new HashMap<>();
        final AtomicInteger ahead = new AtomicInteger();
        volatile SaveLine.No failed;
        int asked;                      // chunks copied so far
        boolean loading;
        long loadingSince;
        long worstTickNs, worstCpuNs, mainNs;       // measured, for the test hook
        final long startedNs = System.nanoTime();

        Reading(SaveLine.Order o) {
            order = o;
            cx1 = o.box.x1() >> 4;
            cz1 = o.box.z1() >> 4;
            wide = (o.box.x2() >> 4) - cx1 + 1;
            chunks = wide * ((o.box.z2() >> 4) - cz1 + 1);
            cells = new BuildCells(o.box);
        }
    }

    private final SmpPolish plugin;
    private final SaveLine line = new SaveLine();
    private final URI endpoint;
    private final String secret;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "smp-polish builds");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });
    private final Map<UUID, Corner[]> corners = new HashMap<>();
    private Reading reading;
    private BukkitTask ticker;
    private Map<String, Object> lastRun = Map.of();         // test hook: what the last save cost

    Builds(SmpPolish plugin) {
        this.plugin = plugin;
        String url = System.getenv().getOrDefault("SMP_BUILDS_URL", "").trim();
        this.secret = System.getenv().getOrDefault("SMP_BOT_SECRET", "").trim();
        this.endpoint = url.isEmpty() || secret.isEmpty() ? null : URI.create(url);
        if (plugin.testHooks().active()) testHooks();
    }

    /** The plots of this server; null = none. */
    void plots(PlotOwners owners) {
        line.owners(owners);
        Bukkit.getOnlinePlayers().forEach(Player::updateCommands);
    }

    private boolean on() { return endpoint != null && line.open(); }

    LiteralCommandNode<CommandSourceStack> node() {
        return Commands.literal("build")
                .requires(s -> on() && s.getExecutor() instanceof Player)
                .executes(c -> { say(player(c.getSource()), "build-usage"); return SINGLE_SUCCESS; })
                .then(Commands.literal("corner1").executes(c -> corner(player(c.getSource()), 0)))
                .then(Commands.literal("corner2").executes(c -> corner(player(c.getSource()), 1)))
                .then(Commands.literal("save")
                        .executes(c -> { say(player(c.getSource()), "build-usage"); return SINGLE_SUCCESS; })
                        .then(Commands.argument("name", StringArgumentType.greedyString())
                                .executes(c -> save(player(c.getSource()), StringArgumentType.getString(c, "name")))))
                .build();
    }

    private static Player player(CommandSourceStack s) { return (Player) s.getExecutor(); }

    /** The block looked at within reach, else the one the feet are in. */
    private int corner(Player p, int n) {
        Block b = p.getTargetBlockExact(6);
        if (b == null) b = p.getLocation().getBlock();
        corner(p, n, new Corner(b.getWorld().getName(), b.getX(), b.getY(), b.getZ()));
        return SINGLE_SUCCESS;
    }

    private void corner(Player p, int n, Corner c) {
        Corner[] cs = corners.computeIfAbsent(p.getUniqueId(), u -> new Corner[2]);
        cs[n] = c;
        if (cs[1 - n] != null && !cs[1 - n].world().equals(c.world())) cs[1 - n] = null;
        BlockBox box = box(cs);
        if (box == null) say(p, "build-corner", "n", n + 1, "x", c.x(), "y", c.y(), "z", c.z());
        else say(p, "build-size", "n", n + 1, "sx", box.sizeX(), "sy", box.sizeY(), "sz", box.sizeZ());
    }

    private static BlockBox box(Corner[] cs) {
        return cs == null || cs[0] == null || cs[1] == null ? null
                : BlockBox.of(cs[0].x(), cs[0].y(), cs[0].z(), cs[1].x(), cs[1].y(), cs[1].z());
    }

    // ---- the plot server's wand and //pos mark the same two corners (PlotWorldEdit)
    void mark(Player p, int n, Block b) { corner(p, n, new Corner(b.getWorld().getName(), b.getX(), b.getY(), b.getZ())); }

    /** The marked box in this world; null = not both corners. */
    BlockBox marked(Player p) {
        Corner[] cs = corners.get(p.getUniqueId());
        BlockBox b = box(cs);
        return b != null && cs[0].world().equals(p.getWorld().getName()) ? b : null;
    }

    /** Null = nothing marked any more. */
    void mark(Player p, BlockBox b) {
        if (b == null) { corners.remove(p.getUniqueId()); return; }
        String w = p.getWorld().getName();
        corners.put(p.getUniqueId(), new Corner[]{new Corner(w, b.x1(), b.y1(), b.z1()), new Corner(w, b.x2(), b.y2(), b.z2())});
    }

    private int save(Player p, String name) {
        Corner[] cs = corners.get(p.getUniqueId());
        BlockBox box = box(cs);
        name = name.strip();
        if (box == null || name.isEmpty()) { say(p, "build-usage"); return 0; }
        if (name.length() > NAME_MAX) name = name.substring(0, NAME_MAX).strip();
        SaveLine.Answer a = line.ask(p.getUniqueId(), cs[0].world(), box, name, plugin.clock().millis());
        if (a.no() != null) { say(p, a.no().key()); return 0; }
        say(p, "build-saving", "name", name);
        if (ticker == null) ticker = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 1, 1);
        return SINGLE_SUCCESS;
    }

    // ------------------------------------------------------------------ reading: main thread, a slice per tick
    private void tick() {
        if (reading == null || !line.alive(reading.order)) {        // done, or the player left
            reading = null;
            SaveLine.Order o = line.next();
            if (o == null) {
                ticker.cancel();
                ticker = null;
                return;
            }
            reading = new Reading(o);
        }
        Reading r = reading;
        SaveLine.No no = r.failed != null ? r.failed : line.check(r.order);
        if (no != null) { end(r, no); return; }
        if (r.loading) {
            if (System.nanoTime() - r.loadingSince > CHUNK_WAIT_NS) end(r, SaveLine.No.UNREADABLE);
            return;
        }
        World w = Bukkit.getWorld(r.order.world);
        if (w == null) { end(r, SaveLine.No.UNREADABLE); return; }
        if (r.asked >= r.chunks || r.ahead.get() >= MAX_AHEAD) return;
        // one chunk a tick, never more: the biggest save takes four seconds of ticks, and no tick carries more than one copy
        int cx = r.cx1 + r.asked % r.wide, cz = r.cz1 + r.asked / r.wide;
        if (w.isChunkLoaded(cx, cz)) {
            measured(r, () -> copy(r, w.getChunkAt(cx, cz)));
            return;
        }
        r.loading = true;                                            // far side of the plot: loaded off the main thread
        r.loadingSince = System.nanoTime();
        w.getChunkAtAsync(cx, cz).whenComplete((chunk, err) -> {     // (Paper completes it on the main thread)
            if (reading != r) return;
            r.loading = false;
            if (chunk == null) r.failed = SaveLine.No.UNREADABLE;
            else measured(r, () -> copy(r, chunk));
        });
    }

    private static void measured(Reading r, Runnable work) {
        long t0 = System.nanoTime(), cpu0 = CPU.getCurrentThreadCpuTime();
        work.run();
        long ns = System.nanoTime() - t0;
        r.mainNs += ns;
        r.worstTickNs = Math.max(r.worstTickNs, ns);
        r.worstCpuNs = Math.max(r.worstCpuNs, CPU.getCurrentThreadCpuTime() - cpu0);
    }

    private void copy(Reading r, Chunk chunk) {
        ChunkSnapshot snap = chunk.getChunkSnapshot(false, false, false);
        r.asked++;
        r.ahead.incrementAndGet();
        boolean last = r.asked == r.chunks;
        work(r, () -> {
            try {
                if (r.failed == null) read(r, snap);
            } finally {
                r.ahead.decrementAndGet();
            }
            if (last && r.failed == null) pack(r);
        });
    }

    /** Main thread: the save is over without a file. */
    private void end(Reading r, SaveLine.No no) {
        r.failed = no;                              // (the worker drops what it still holds)
        line.done(r.order);
        if (reading == r) reading = null;
        tell(r.order, no.key());
    }

    // ------------------------------------------------------------------ the worker thread
    private void work(Reading r, Runnable job) {
        try {
            worker.execute(() -> {
                try {
                    job.run();
                } catch (RuntimeException e) {
                    plugin.getLogger().log(java.util.logging.Level.WARNING, "builds: reading failed", e);
                    r.failed = SaveLine.No.UNREADABLE;
                }
            });
        } catch (RejectedExecutionException e) {
            r.failed = SaveLine.No.UNREADABLE;      // the server is stopping
        }
    }

    private static void read(Reading r, ChunkSnapshot snap) {
        BlockBox b = r.order.box;
        int bx = snap.getX() << 4, bz = snap.getZ() << 4;
        int x1 = Math.max(b.x1(), bx), x2 = Math.min(b.x2(), bx + 15), z1 = Math.max(b.z1(), bz), z2 = Math.min(b.z2(), bz + 15);
        for (int y = b.y1(); y <= b.y2(); y++) for (int z = z1; z <= z2; z++) for (int x = x1; x <= x2; x++) {
            BlockData d = snap.getBlockData(x - bx, y, z - bz);
            Integer i = r.index.get(d);
            if (i == null) {
                i = r.cells.indexOf(d.getAsString());
                if (i < 0) { r.failed = SaveLine.No.TOO_DETAILED; return; }
                r.index.put(d, i);
            }
            if (i != 0) r.cells.set(x - b.x1(), y - b.y1(), z - b.z1(), i);
        }
    }

    private void pack(Reading r) {
        if (r.cells.solid() == 0) { r.failed = SaveLine.No.EMPTY; return; }
        byte[] file = LitematicWriter.write(r.order.name, Bukkit.getUnsafe().getDataVersion(), r.cells);
        if (file.length > SaveLine.MAX_FILE) { r.failed = SaveLine.No.TOO_DETAILED; return; }
        byte[] body = SavePost.body(file);
        if (plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, () -> send(r, body));
    }

    // ------------------------------------------------------------------ sending
    /** Main thread. Whose plot is it now, one last time; then the file leaves. */
    private void send(Reading r, byte[] body) {
        if (!line.alive(r.order)) return;                         // left the game meanwhile
        SaveLine.No no = line.send(r.order);
        if (reading == r) reading = null;
        if (no != null) { end(r, no); return; }
        lastRun = Map.of("chunks", r.chunks, "blocks", r.cells.solid(), "bytes", body.length, "mainMs", r.mainNs / 1e6,
                "worstTickMs", r.worstTickNs / 1e6, "worstTickCpuMs", r.worstCpuNs / 1e6, "totalMs", (System.nanoTime() - r.startedNs) / 1e6);
        Player p = Bukkit.getPlayer(r.order.player);
        if (p == null) { line.done(r.order); return; }
        HttpRequest req = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(30))
                .header("Content-Type", SavePost.CONTENT_TYPE).header("X-SMP-Secret", secret)
                .header("X-SMP-Player", p.getName())              // who ran the command, as the proxy forwarded them
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
        http.sendAsync(req, HttpResponse.BodyHandlers.ofString()).whenComplete((res, err) -> {
            if (plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, () -> answered(r, err == null ? res : null));
        });
    }

    private void answered(Reading r, HttpResponse<String> res) {
        line.done(r.order);
        JsonObject o = null;
        try {
            if (res != null) o = JsonParser.parseString(res.body()).getAsJsonObject();
        } catch (RuntimeException ignored) {
            // not one of the gateway's own answers: an old gateway, or one that is restarting
        }
        if (res != null && res.statusCode() == 201 && o != null) {
            tell(r.order, "build-saved", "name", r.order.name, "blocks", String.format(java.util.Locale.ROOT, "%,d", r.cells.solid()));
        } else if (o != null && o.has("error")) {
            tell(r.order, "build-refused", "reason", o.get("error").getAsString());
        } else {
            plugin.getLogger().warning("builds: the gateway " + (res == null ? "is unreachable" : "answered HTTP " + res.statusCode()));
            tell(r.order, "build-unreachable");
        }
    }

    @EventHandler
    void onQuit(PlayerQuitEvent e) {
        corners.remove(e.getPlayer().getUniqueId());
        line.left(e.getPlayer().getUniqueId());
    }

    void shutdown() {
        worker.shutdownNow();
    }

    private void tell(SaveLine.Order o, String key, Object... values) {
        Player p = Bukkit.getPlayer(o.player);
        if (p != null) say(p, key, values);
    }

    private void say(Player p, String key, Object... values) {
        TagResolver[] tags = new TagResolver[values.length / 2];
        for (int i = 0; i < tags.length; i++) tags[i] = Placeholder.unparsed((String) values[2 * i], String.valueOf(values[2 * i + 1]));
        plugin.messenger().send(p, key, Messenger.Channel.CHAT, tags);
    }

    // ------------------------------------------------------------------ test hooks (SMP_POLISH_TEST=1 only)
    /** Stands in for the plots until the plot server exists: name of the owner -> one box. */
    private void testHooks() {
        Map<String, BlockBox> owned = new HashMap<>();
        plugin.testHooks().state("build-plot", a -> {            // <owner> x1 y1 z1 x2 y2 z2 | <owner> none | off
            String[] f = a.split(" ");
            if ("off".equals(a)) { owned.clear(); plots(null); return Map.of("on", on()); }
            if (f.length == 2) owned.remove(f[0]);
            else owned.put(f[0], BlockBox.of(Integer.parseInt(f[1]), Integer.parseInt(f[2]), Integer.parseInt(f[3]),
                    Integer.parseInt(f[4]), Integer.parseInt(f[5]), Integer.parseInt(f[6])));
            if (!line.open()) plots((who, world, box) -> {
                Player p = Bukkit.getPlayer(who);
                BlockBox mine = p == null ? null : owned.get(p.getName());
                return mine != null && mine.contains(box);
            });
            return Map.of("on", on());
        });
        plugin.testHooks().state("build-corners", a -> {         // <player> x1 y1 z1 x2 y2 z2
            String[] f = a.split(" ");
            Player p = Bukkit.getPlayerExact(f[0]);
            for (int n = 0; n < 2; n++) corner(p, n, new Corner(p.getWorld().getName(), Integer.parseInt(f[1 + 3 * n]),
                    Integer.parseInt(f[2 + 3 * n]), Integer.parseInt(f[3 + 3 * n])));
            return Map.of();
        });
        plugin.testHooks().state("build-run", a -> {             // <player> <command line>, as that player
            int i = a.indexOf(' ');
            return Map.of("known", Bukkit.getPlayerExact(a.substring(0, i)).performCommand(a.substring(i + 1)));
        });
        plugin.testHooks().state("build-last", a -> {            // what the last save cost; "" = forget it
            Map<String, Object> m = new HashMap<>(lastRun);
            m.put("inLine", line.size());
            return m;
        });
    }
}
