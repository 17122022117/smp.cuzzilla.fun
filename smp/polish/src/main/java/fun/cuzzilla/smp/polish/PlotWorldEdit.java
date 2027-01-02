package fun.cuzzilla.smp.polish;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.tree.LiteralCommandNode;
import fun.cuzzilla.smp.polish.core.plot.EditBudget;
import fun.cuzzilla.smp.polish.core.plot.EditCommands;
import fun.cuzzilla.smp.polish.core.plot.EditShape;
import fun.cuzzilla.smp.polish.core.plot.PlotGrid;
import fun.cuzzilla.smp.polish.core.schem.BlockBox;
import fun.cuzzilla.smp.polish.core.schem.SaveLine;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

import static com.mojang.brigadier.Command.SINGLE_SUCCESS;

/**
 * WorldEdit on the plots (docs/PLOTWORLD-PLAN.md § 2): the commands builders know, one plot at a time. The words are checked
 * by {@link EditCommands}, whose plot it is by {@link Plots}, how much by {@link EditBudget}; {@link FaweEngine} does the work
 * on two background threads. The marked box is the one {@code /build save} uses. Undo, clipboard, mask and brushes are kept
 * here, per player, and are gone when they leave.
 */
final class PlotWorldEdit implements Listener {
    private static final Material WAND = Material.WOODEN_AXE;
    private static final int REACH = 100, MAX_UNDO = 15;
    private static final long MAX_UNDO_BYTES = 20L << 20;
    /** Blocks with data (chests, signs, hoppers) on one plot, as far as its chunks are loaded. */
    static final int MAX_TILES_PER_PLOT = 4_000;

    /** What one player has going. Main thread only. */
    private static final class Desk {
        final ArrayDeque<FaweEngine.Undo> undo = new ArrayDeque<>(), redo = new ArrayDeque<>();
        final Map<Material, EditCommands.Parsed> brushes = new EnumMap<>(Material.class);
        FaweEngine.Clip clip;
        String mask = "";
    }

    private final SmpPolish plugin;
    private final Plots plots;
    private final FaweEngine engine;
    private final EditBudget budget = new EditBudget();
    private final Map<UUID, Desk> desks = new HashMap<>();
    private final Set<String> off;
    private final List<String> offers;
    private final ExecutorService workers = Executors.newSingleThreadExecutor(r -> {      // one edit at a time: FaweEngine.ONE
        Thread t = new Thread(r, "smp-polish plots");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY + 1);
        return t;
    });

    PlotWorldEdit(SmpPolish plugin, Plots plots) {
        this.plugin = plugin;
        this.plots = plots;
        this.off = offBlocks();
        Set<String> ids = new TreeSet<>();
        for (Material m : Material.values()) if (block(m) && !off.contains(m.getKey().getKey())) ids.add(m.getKey().getKey());
        this.offers = List.copyOf(ids);
        Set<String> full = new TreeSet<>();
        off.forEach(b -> full.add("minecraft:" + b));
        this.engine = new FaweEngine(plugin.getLogger(), full);
        Bukkit.getScheduler().runTaskTimer(plugin, this::outlines, 10, 10);
        plugin.getLogger().info("plots: WorldEdit commands on (FastAsyncWorldEdit " + FaweEngine.version() + ")");
        if (plugin.testHooks().active()) testHooks();
    }

    @SuppressWarnings("deprecation")
    private static boolean block(Material m) { return !m.isLegacy() && m.isBlock(); }

    /** The test plot's list of banned items, plus what is no item at all but does something by itself. */
    private Set<String> offBlocks() {
        Set<String> out = new TreeSet<>(Set.of("fire", "soul_fire", "nether_portal", "end_portal", "end_gateway", "moving_piston", "piston_head",
                "wither_skeleton_wall_skull", "light", "barrier", "reinforced_deepslate", "sculk_shrieker", "sculk_catalyst", "sculk_sensor",
                "calibrated_sculk_sensor", "dragon_egg", "bedrock"));
        var banned = new fun.cuzzilla.smp.polish.core.ItemRules(plugin.publicConfig().getStringList("test-guard.banned-items"));
        for (Material m : Material.values()) if (block(m) && banned.banned(m.getKey().getKey())) out.add(m.getKey().getKey());
        return Set.copyOf(out);
    }

    private static boolean known(String name) {
        Material m = Material.matchMaterial("minecraft:" + name);
        return m != null && block(m);
    }

    private Desk desk(Player p) { return desks.computeIfAbsent(p.getUniqueId(), u -> new Desk()); }

    // ------------------------------------------------------------------ commands
    /** "/set" is what the game calls "//set". */
    List<LiteralCommandNode<CommandSourceStack>> nodes() {
        List<LiteralCommandNode<CommandSourceStack>> out = new ArrayList<>();
        for (String name : EditCommands.names()) out.add(Commands.literal(name)
                .requires(s -> s.getExecutor() instanceof Player)
                .executes(c -> { run((Player) c.getSource().getExecutor(), "/" + name); return SINGLE_SUCCESS; })
                .then(Commands.argument("args", StringArgumentType.greedyString())
                        .suggests((c, b) -> {
                            String rest = b.getRemaining();
                            var at = b.createOffset(b.getStart() + rest.lastIndexOf(' ') + 1);
                            EditCommands.complete(name, rest, offers).forEach(at::suggest);
                            return at.buildFuture();
                        })
                        .executes(c -> {
                            run((Player) c.getSource().getExecutor(), "/" + name + " " + StringArgumentType.getString(c, "args"));
                            return SINGLE_SUCCESS;
                        }))
                .build());
        return out;
    }

    void run(Player p, String typed) {
        if (!plots.here(p)) return;
        EditCommands.Parsed c = EditCommands.parse(typed, PlotWorldEdit::known, b -> !off.contains(b));
        if (c.ok()) for (String w : c.blocks()) if (!FaweEngine.real(w)) {
            say(p, EditCommands.No.BLOCK.key(), "word", w);
            return;
        }
        if (!c.ok()) {
            say(p, c.no().key(), "word", c.word(), "usage", c.usage());
            return;
        }
        Location l = p.getLocation();
        int[] at = {l.getBlockX(), l.getBlockY(), l.getBlockZ()};
        switch (c.kind()) {
            case SELECT -> select(p, c);
            case BOX, COPY -> box(p, c, at);
            case HERE -> {
                if (c.name().equals("/paste") && desk(p).clip == null) say(p, "plot-we-nothing-copied");
                else start(p, c, PlotGrid.at(at[0], at[2]), null, at, null, false);
            }
            case UNDO -> undo(p, c.count(0, 1), false);
            case REDO -> undo(p, c.count(0, 1), true);
            case BRUSH -> bind(p, c);
            default -> throw new IllegalStateException(c.name());
        }
    }

    private void select(Player p, EditCommands.Parsed c) {
        Desk d = desk(p);
        Location l = p.getLocation();
        List<String> a = c.args();
        switch (c.name()) {
            case "/wand" -> {
                if (!p.getInventory().contains(WAND)) p.getInventory().addItem(new ItemStack(WAND));
                say(p, "plot-we-wand");
            }
            case "/pos1", "/pos2" -> {
                int n = c.name().charAt(4) - '1';
                if (a.get(0).isEmpty()) { plugin.builds().mark(p, n, l.getBlock()); return; }
                String[] f = a.get(0).split(",");
                int x = Integer.parseInt(f[0]), y = Integer.parseInt(f[1]), z = Integer.parseInt(f[2]);
                if (PlotGrid.at(x, z) == null || y < PlotGrid.MIN_Y || y > PlotGrid.MAX_Y) say(p, "plot-we-edge");
                else plugin.builds().mark(p, n, p.getWorld().getBlockAt(x, y, z));
            }
            case "/hpos1", "/hpos2" -> {
                Block b = p.getTargetBlockExact(REACH);
                if (b == null) say(p, "plot-we-no-block");
                else plugin.builds().mark(p, c.name().charAt(5) - '1', b);
            }
            case "/desel" -> {
                plugin.builds().mark(p, (BlockBox) null);
                say(p, "plot-we-desel");
            }
            case "/mask" -> {
                d.mask = a.get(0);
                if (d.mask.isEmpty()) say(p, "plot-we-mask-off");
                else say(p, "plot-we-mask", "mask", d.mask);
            }
            case "/rotate", "/flip" -> {
                if (d.clip == null) { say(p, "plot-we-nothing-copied"); return; }
                d.clip = c.name().equals("/rotate") ? d.clip.rotate(Integer.parseInt(a.get(0)))
                        : d.clip.flip(EditShape.direction(word(a.get(0)), l.getYaw(), l.getPitch()));
                say(p, "plot-we-turned");
            }
            default -> resize(p, c);
        }
    }

    private static String word(String w) { return w.isEmpty() ? null : w; }

    /** //size, //expand, //contract, //shift. */
    private void resize(Player p, EditCommands.Parsed c) {
        BlockBox b = plugin.builds().marked(p);
        if (b == null) { say(p, "plot-we-no-selection"); return; }
        List<String> a = c.args();
        Location l = p.getLocation();
        if (c.name().equals("/expand") && a.get(0).equals("vert"))
            b = new BlockBox(b.x1(), PlotGrid.MIN_Y, b.z1(), b.x2(), PlotGrid.MAX_Y, b.z2());
        else if (!c.name().equals("/size")) {
            boolean back = !c.name().equals("/shift") && a.get(1).matches("\\d+");
            String dir = c.name().equals("/shift") ? a.get(1) : back || a.get(1).isEmpty() ? a.get(2) : a.get(1);
            EditShape.Step d = EditShape.direction(word(dir), l.getYaw(), l.getPitch());
            int n = Integer.parseInt(a.get(0)), m = back ? Integer.parseInt(a.get(1)) : 0;
            b = switch (c.name()) {
                case "/expand" -> EditShape.expand(b, d, n, m);
                case "/contract" -> EditShape.contract(b, d, n, m);
                default -> EditShape.shift(b, d.times(n));
            };
        }
        if (b == null) { say(p, "plot-we-too-small"); return; }
        if (EditShape.plotOf(b) == null) { say(p, "plot-we-edge"); return; }
        plugin.builds().mark(p, b);
        say(p, "plot-we-size", "sx", b.sizeX(), "sy", b.sizeY(), "sz", b.sizeZ(), "blocks", number(b.volume()), "save", plugin.builds().button(p));
    }

    private void box(Player p, EditCommands.Parsed c, int[] at) {
        BlockBox b = plugin.builds().marked(p);
        if (b == null) { say(p, "plot-we-no-selection"); return; }
        PlotGrid.Cell cell = EditShape.plotOf(b);
        if (cell == null) { say(p, "plot-we-edge"); return; }
        EditShape.Step d = null;
        BlockBox after = null;
        if (c.name().equals("/move") || c.name().equals("/stack")) {
            d = EditShape.direction(word(c.args().get(1)), p.getLocation().getYaw(), p.getLocation().getPitch());
            int n = c.count(0, 1);
            after = EditShape.shift(b, (c.name().equals("/move") ? d : EditShape.stride(b, d)).times(n));
            if (!cell.box().contains(after)) { say(p, "plot-we-over-edge"); return; }
        }
        if (c.kind() == EditCommands.Kind.COPY) {
            if (!plots.book().get(cell).owner().equals(p.getUniqueId())) { say(p, "plot-we-copy-not-yours"); return; }
            if (b.volume() > SaveLine.MAX_VOLUME) { say(p, "plot-we-copy-too-big"); return; }
        }
        start(p, c, cell, b, at, d, false);
        if (after != null && c.flags().contains('s') && budget.busy(p.getUniqueId())) plugin.builds().mark(p, after);
    }

    // ------------------------------------------------------------------ one edit
    private void start(Player p, EditCommands.Parsed c, PlotGrid.Cell cell, BlockBox box, int[] at, EditShape.Step step, boolean brush) {
        UUID who = p.getUniqueId();
        if (!plots.mayBuild(who, cell)) { say(p, "plot-we-not-here"); return; }
        int limit = allowance(p, brush);
        if (limit <= 0) return;
        Desk d = desk(p);
        var job = new FaweEngine.Job(who, p.getWorld(), cell, c, box, at, step, d.mask, limit, d.clip);
        work(who, () -> {
            // asked again here: they may have been removed from the plot while this waited for its turn
            FaweEngine.Result r = plots.mayBuild(who, cell) ? engine.run(job) : FaweEngine.Result.no("plot-we-not-here", 0);
            main(() -> finished(job, r, brush), r.undo());
        });
    }

    /** Blocks they may change now; 0 = no (they were told). Ends with {@link EditBudget#done}. */
    private int allowance(Player p, boolean quiet) {
        long now = plugin.clock().millis();
        int n = budget.start(p.getUniqueId(), now);
        if (n < 0 && !quiet) say(p, "plot-we-busy");
        if (n == 0) say(p, "plot-we-minute", "s", budget.waitSeconds(p.getUniqueId(), now));
        return n;
    }

    private void work(UUID who, Runnable r) {
        try {
            workers.execute(r);
        } catch (RejectedExecutionException e) {
            budget.done(who, 0, plugin.clock().millis());        // the server is stopping
        }
    }

    private void main(Runnable r, FaweEngine.Undo orElseForget) {
        if (plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, r);
        else if (orElseForget != null) engine.forget(orElseForget);
    }

    private void finished(FaweEngine.Job j, FaweEngine.Result r, boolean brush) {
        if (r.no() == null && r.undo() != null && tiles(j.world(), j.plot()) > MAX_TILES_PER_PLOT) {
            work(j.who(), () -> {
                engine.back(j.world(), r.undo(), false);
                engine.forget(r.undo());
                main(() -> finished(j, FaweEngine.Result.no("plot-we-too-many-tiles", (int) Math.min(Integer.MAX_VALUE, r.charged())), brush), null);
            });
            return;
        }
        budget.done(j.who(), (int) r.charged(), plugin.clock().millis());
        Player p = Bukkit.getPlayer(j.who());
        if (p == null) {                                          // left while it ran: the edit stays, nothing to undo it with
            if (r.undo() != null) later(List.of(r.undo()));
            return;
        }
        plugin.testHooks().log("SMPPLOT", Map.of("event", "edit", "player", p.getName(), "command", j.cmd().name(), "no", String.valueOf(r.no()),
                "changed", r.changed(), "charged", r.charged(), "cut", r.cut()));
        if (r.no() != null) {
            String key = r.no().equals("plot-we-too-big") && j.limit() < EditBudget.PER_EDIT ? "plot-we-minute" : r.no();
            say(p, key, "s", budget.waitSeconds(j.who(), plugin.clock().millis()), "limit", number(EditBudget.PER_EDIT));
            return;
        }
        Desk d = desk(p);
        if (r.clip() != null) d.clip = r.clip();
        if (r.lands() != null && j.cmd().flags().contains('s') && EditShape.plotOf(r.lands()) != null) plugin.builds().mark(p, r.lands());
        if (r.undo() != null) {
            d.undo.push(r.undo());
            later(List.copyOf(d.redo));
            d.redo.clear();
            trim(d);
        }
        if (r.clip() != null) say(p, "plot-we-copied", "blocks", number(r.clip().volume()));
        else if (brush) {
            if (r.cut()) plugin.messenger().send(p, "plot-we-cut-short", Messenger.Channel.ACTIONBAR);
        } else say(p, r.cut() ? "plot-we-done-cut" : "plot-we-done", "blocks", number(r.changed()));
    }

    private static int tiles(org.bukkit.World w, PlotGrid.Cell c) {
        int n = 0;
        for (int x = c.minX() >> 4; x <= c.maxX() >> 4; x++) for (int z = c.minZ() >> 4; z <= c.maxZ() >> 4; z++)
            if (w.isChunkLoaded(x, z)) n += w.getChunkAt(x, z).getTileEntities(false).length;
        return n;
    }

    private void trim(Desk d) {
        long bytes = 0;
        for (FaweEngine.Undo u : d.undo) bytes += FaweEngine.onDisk(u);
        List<FaweEngine.Undo> old = new ArrayList<>();
        while (d.undo.size() > MAX_UNDO || bytes > MAX_UNDO_BYTES && d.undo.size() > 1) {
            FaweEngine.Undo u = d.undo.removeLast();
            bytes -= FaweEngine.onDisk(u);
            old.add(u);
        }
        later(old);
    }

    /** Deletes undo files in the background. */
    private void later(List<FaweEngine.Undo> old) {
        if (old.isEmpty()) return;
        try {
            workers.execute(() -> old.forEach(engine::forget));
        } catch (RejectedExecutionException e) {
            old.forEach(engine::forget);
        }
    }

    private void undo(Player p, int times, boolean redo) {
        Desk d = desk(p);
        ArrayDeque<FaweEngine.Undo> from = redo ? d.redo : d.undo, to = redo ? d.undo : d.redo;
        if (from.isEmpty()) { say(p, redo ? "plot-we-no-redo" : "plot-we-no-undo"); return; }
        UUID who = p.getUniqueId();
        FaweEngine.Undo u = from.peek();
        if (!plots.mayBuild(who, u.plot())) {                     // removed from that plot since
            later(List.of(from.pop()));
            say(p, "plot-we-undo-gone");
            return;
        }
        int limit = allowance(p, false);
        if (limit <= 0) return;
        if (u.blocks() > limit) {
            budget.done(who, 0, plugin.clock().millis());
            say(p, "plot-we-minute", "s", budget.waitSeconds(who, plugin.clock().millis()));
            return;
        }
        from.pop();
        org.bukkit.World w = p.getWorld();
        work(who, () -> {
            boolean ok = plots.mayBuild(who, u.plot()) && engine.back(w, u, redo);
            main(() -> {
                budget.done(who, ok ? (int) u.blocks() : 0, plugin.clock().millis());
                if (!ok || !p.isOnline()) {
                    later(List.of(u));
                    if (!ok && p.isOnline()) say(p, "plot-we-failed");
                    return;
                }
                to.push(u);
                plugin.testHooks().log("SMPPLOT", Map.of("event", redo ? "redo" : "undo", "player", p.getName(), "changed", u.blocks()));
                if (times > 1 && !from.isEmpty()) undo(p, times - 1, redo);
                else say(p, redo ? "plot-we-redone" : "plot-we-undone");
            }, u);
        });
    }

    // ------------------------------------------------------------------ wand and brushes
    private void bind(Player p, EditCommands.Parsed c) {
        Material held = p.getInventory().getItemInMainHand().getType();
        boolean none = c.args().get(0).equals("none");
        if (held.isAir() || held.isBlock() || held == WAND) { say(p, "plot-we-brush-item"); return; }
        if (none) {
            desk(p).brushes.remove(held);
            say(p, "plot-we-brush-off");
        } else if (c.args().get(1).isEmpty()) {
            say(p, "plot-we-usage", "word", "", "usage", c.usage());
        } else {
            desk(p).brushes.put(held, c);
            say(p, "plot-we-brush", "item", held.getKey().getKey().replace('_', ' '));
        }
    }

    private static final long ASK_GAP_MS = 1000;
    private final Map<UUID, Long> asked = new HashMap<>();

    /** Before everything else that looks at clicks: a wand or a brush never touches the block it points at. */
    @EventHandler(priority = EventPriority.LOWEST)
    void onClick(PlayerInteractEvent e) {
        Player p = e.getPlayer();
        if (e.getHand() != EquipmentSlot.HAND || e.getItem() == null || !plots.here(p)) return;
        Material held = e.getItem().getType();
        boolean left = e.getAction() == Action.LEFT_CLICK_BLOCK, right = e.getAction() == Action.RIGHT_CLICK_BLOCK;
        // sneak + use, at a block or into the air: save what is marked (the one way that works on every device)
        if (held == WAND && p.isSneaking() && !left && e.getAction() != Action.LEFT_CLICK_AIR && plugin.builds().marked(p) != null) {
            stop(e);
            long now = plugin.clock().millis();
            Long before = asked.put(p.getUniqueId(), now);           // (a held button clicks five times a second)
            if (before == null || now - before >= ASK_GAP_MS) plugin.builds().askName(p);
            return;
        }
        if (held == WAND && (left || right)) {
            stop(e);
            plugin.builds().mark(p, left ? 0 : 1, e.getClickedBlock());
            if (plugin.builds().savable(p)) plugin.hints().offer(p, "build-save");
            return;
        }
        if (!right && e.getAction() != Action.RIGHT_CLICK_AIR) return;
        Desk d = desks.get(p.getUniqueId());
        EditCommands.Parsed brush = d == null ? null : d.brushes.get(held);
        if (brush == null) return;
        stop(e);
        Block b = p.getTargetBlockExact(REACH);
        if (b == null) return;
        PlotGrid.Cell cell = PlotGrid.at(b.getX(), b.getZ());
        start(p, brush, cell, null, new int[]{b.getX(), b.getY(), b.getZ()}, null, true);
    }

    private static void stop(PlayerInteractEvent e) {
        e.setUseInteractedBlock(Event.Result.DENY);
        e.setUseItemInHand(Event.Result.DENY);
        e.setCancelled(true);
    }

    private static final Particle.DustOptions LINE = new Particle.DustOptions(Color.fromRGB(Brand.GLOW.value()), 1f);

    /** Whoever holds the wand sees the box they marked, and nobody else does. */
    private void outlines() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.getInventory().getItemInMainHand().getType() != WAND) continue;
            BlockBox b = plugin.builds().marked(p);
            if (b == null) continue;
            double[] x = {b.x1(), b.x2() + 1}, y = {b.y1(), b.y2() + 1}, z = {b.z1(), b.z2() + 1};
            for (int i = 0; i < 2; i++) for (int j = 0; j < 2; j++) {
                edge(p, x[0], y[i], z[j], x[1] - x[0], 0, 0);
                edge(p, x[i], y[0], z[j], 0, y[1] - y[0], 0);
                edge(p, x[i], y[j], z[0], 0, 0, z[1] - z[0]);
            }
        }
    }

    private static void edge(Player p, double x, double y, double z, double dx, double dy, double dz) {
        int n = (int) Math.min(16, dx + dy + dz);
        for (int i = 0; i <= n; i++)
            p.spawnParticle(Particle.DUST, x + dx * i / n, y + dy * i / n, z + dz * i / n, 1, 0, 0, 0, 0, LINE, true);
    }

    // ------------------------------------------------------------------ clearing a plot, leaving, stopping
    /** The whole plot back to grass; {@code then} on the main thread. What anyone could undo there is forgotten. */
    void clear(org.bukkit.World w, PlotGrid.Cell c, java.util.function.Consumer<Boolean> then) {
        List<FaweEngine.Undo> gone = new ArrayList<>();
        for (Desk d : desks.values()) for (ArrayDeque<FaweEngine.Undo> q : List.of(d.undo, d.redo))
            q.removeIf(u -> u.plot().equals(c) && gone.add(u));
        later(gone);
        try {
            workers.execute(() -> {
                boolean ok = engine.clear(w, c);
                main(() -> then.accept(ok), null);
            });
        } catch (RejectedExecutionException e) {
            then.accept(false);
        }
    }

    @EventHandler
    void onQuit(PlayerQuitEvent e) {
        asked.remove(e.getPlayer().getUniqueId());
        Desk d = desks.remove(e.getPlayer().getUniqueId());
        if (d == null) return;
        List<FaweEngine.Undo> old = new ArrayList<>(d.undo);
        old.addAll(d.redo);
        later(old);
    }

    void shutdown() { workers.shutdownNow(); }

    private static String number(long n) { return String.format(Locale.ROOT, "%,d", n); }

    private void say(Player p, String key, Object... values) { plots.say(p, key, values); }

    // ------------------------------------------------------------------ test hooks (SMP_POLISH_TEST=1 only)
    private void testHooks() {
        plugin.testHooks().state("plot-desk", a -> {
            Player p = Bukkit.getPlayerExact(a);
            Desk d = p == null ? null : desks.get(p.getUniqueId());
            BlockBox b = p == null ? null : plugin.builds().marked(p);
            Map<String, Object> m = new HashMap<>();
            m.put("busy", p != null && budget.busy(p.getUniqueId()));
            m.put("undo", d == null ? 0 : d.undo.size());
            m.put("redo", d == null ? 0 : d.redo.size());
            m.put("clip", d == null || d.clip == null ? 0 : d.clip.volume());
            m.put("mask", d == null ? "" : d.mask);
            m.put("box", b == null ? List.of() : List.of(b.x1(), b.y1(), b.z1(), b.x2(), b.y2(), b.z2()));
            m.put("off", new TreeSet<>(off));
            return m;
        });
        // <n>: the biggest edit there is, at once on n plots far out where nobody builds, taken back again; the answer comes as
        // SMPPLOT {"event":"bench"} when all are done. For tools/plots-measure.sh and the lag test: no player needed.
        plugin.testHooks().state("plot-bench", a -> {
            int n = Integer.parseInt(a.strip());
            org.bukkit.World w = Bukkit.getWorlds().getFirst();
            var set = EditCommands.parse("//set 50%oak_stairs[facing=east],50%stone", PlotWorldEdit::known, b -> true);
            long began = System.nanoTime();
            var left = new java.util.concurrent.atomic.AtomicInteger(n);
            var edits = new java.util.concurrent.ConcurrentLinkedQueue<Long>();
            var backs = new java.util.concurrent.ConcurrentLinkedQueue<Long>();
            for (int i = 0; i < n; i++) {
                PlotGrid.Cell c = new PlotGrid.Cell(20 + i, 20);
                BlockBox b = new BlockBox(c.minX(), 100, c.minZ(), c.minX() + 124, 107, c.minZ() + 99);     // 100,000
                var job = new FaweEngine.Job(new UUID(7, i), w, c, set, b, new int[]{c.minX(), 100, c.minZ()}, null, "", EditBudget.PER_EDIT, null);
                workers.execute(() -> {
                    long t = System.nanoTime();
                    FaweEngine.Result r = engine.run(job);
                    edits.add((System.nanoTime() - t) / 1_000_000);
                    t = System.nanoTime();
                    if (r.undo() != null) { engine.back(w, r.undo(), false); engine.forget(r.undo()); }
                    backs.add((System.nanoTime() - t) / 1_000_000);
                    if (left.decrementAndGet() == 0) main(() -> plugin.testHooks().log("SMPPLOT", Map.of("event", "bench", "player", "",
                            "plots", n, "changed", r.changed(), "editMs", List.copyOf(edits), "undoMs", List.copyOf(backs),
                            "allMs", (System.nanoTime() - began) / 1_000_000)), null);
                });
            }
            return Map.of("started", n);
        });
    }
}
