package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.Vein;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.type.Leaves;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockDropItemEvent;
import org.bukkit.inventory.ItemStack;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Veinminer (DECISIONS.md § Season QoL): sneak + mine an ore with a pickaxe that can harvest it, or a log of a
 * natural tree with an axe → the connected vein/tree goes too (max veinminer.max-blocks, nearest first).
 * <p>
 * Every extra block is broken through {@link Player#breakBlock}, i.e. exactly as if the player mined it: tool wear
 * (Unbreaking applies), Fortune/Silk Touch drops, XP, statistics and vanilla's 0.005 exhaustion per block. On top of
 * that, veinminer.exhaustion-per-block (owner: "cost hunger as if mined normally") adds the difference to vanilla's
 * value. It stops before the tool would break and when food reaches 0. Drops and XP gather at the first block.
 */
final class Veinminer implements Listener {
    static final float VANILLA_EXHAUSTION = 0.005f;

    private final SmpPolish plugin;
    private boolean busy;               // breaking a vein right now (main thread only): our own breaks don't chain
    private Location gather;
    private int xpPool;
    private volatile Map<String, Object> last = Map.of();

    Veinminer(SmpPolish plugin) {
        this.plugin = plugin;
        plugin.testHooks().state("vein-last", a -> last);
    }

    private boolean on() {
        return plugin.settings().on("veinminer.enabled");
    }

    private static boolean pickaxe(ItemStack it) { return it != null && Tag.ITEMS_PICKAXES.isTagged(it.getType()); }

    private static boolean axe(ItemStack it) { return it != null && Tag.ITEMS_AXES.isTagged(it.getType()); }

    /** The vein group this player could veinmine at b with this tool, if any (sneaking aside). */
    private Optional<Vein.Group> eligible(Player p, Block b, ItemStack tool) {
        if (!on() || !plugin.settings().play(b.getWorld())) return Optional.empty();
        if (p.getGameMode() != GameMode.SURVIVAL && p.getGameMode() != GameMode.ADVENTURE) return Optional.empty();
        Optional<Vein.Group> g = Vein.group(b.getType().getKey().getKey());
        if (g.isEmpty()) return g;
        boolean ok = switch (g.get().kind()) {
            case ORE -> plugin.settings().on("veinminer.ores") && pickaxe(tool) && b.isPreferredTool(tool);
            case TREE -> plugin.settings().on("veinminer.trees") && axe(tool);
        };
        return ok ? g : Optional.empty();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onBreak(BlockBreakEvent e) {
        if (busy) {
            // one of our own breaks: collect its XP into one orb at the first block
            xpPool += e.getExpToDrop();
            e.setExpToDrop(0);
            return;
        }
        Player p = e.getPlayer();
        Block b = e.getBlock();
        ItemStack tool = p.getInventory().getItemInMainHand();
        Optional<Vein.Group> g = eligible(p, b, tool);
        if (g.isEmpty()) return;
        if (plugin.placed().placed(b.getWorld(), b.getX(), b.getY(), b.getZ())) return;   // a build, not a tree/vein
        if (!p.isSneaking()) {
            plugin.hints().offer(p, "veinminer");
            return;
        }
        World w = b.getWorld();
        Vein.P origin = new Vein.P(b.getX(), b.getY(), b.getZ());
        int max = Math.max(1, plugin.settings().merged().getInt("veinminer.max-blocks"));
        var res = Vein.find(origin, pos -> typeAt(w, pos), pos -> canopy(w, pos, g.get()), max);
        if (res.isEmpty() || res.get().blocks().size() <= 1) {
            record(p, g.get(), 1, 1, "single", 0);
            return;
        }
        List<Vein.P> rest = res.get().blocks().subList(1, res.get().blocks().size());
        Material toolType = tool.getType();
        Location at = b.getLocation().add(0.5, 0.5, 0.5);
        // the first block breaks normally now; the rest from the next tick on (their types were captured in the plan)
        breakRest(p, w, g.get(), rest, toolType, at);
    }

    /**
     * Breaks the rest of the vein over several ticks, veinminer.tick-budget-ms of work per tick (a full 64-block vein
     * in one tick stalled the server ~100 ms even on a fast PC: qol/test_zy_perf.py). Every block re-checks tool,
     * food and world.
     */
    private void breakRest(Player p, World w, Vein.Group g, List<Vein.P> rest, Material toolType, Location at) {
        float extra = Vein.extraExhaustion((float) plugin.settings().merged().getDouble("veinminer.exhaustion-per-block"), VANILLA_EXHAUSTION);
        // time budget per tick (always at least one block): a slow CPU simply does fewer per tick
        long budgetNs = (long) (Math.max(0.2, plugin.settings().merged().getDouble("veinminer.tick-budget-ms")) * 1_000_000L);
        int[] next = {0}, broken = {1}, xp = {0};
        long[] maxBatchNs = {0};
        List<Long> batches = new java.util.ArrayList<>();
        String[] stop = {"done"};
        Bukkit.getScheduler().runTaskTimer(plugin, task -> {
            boolean finished = false;
            if (!p.isOnline() || p.getWorld() != w) { stop[0] = "left"; finished = true; }
            long t0 = System.nanoTime();
            busy = true;
            gather = at;
            xpPool = 0;
            try {
                for (int n = 0; !finished && (n == 0 || System.nanoTime() - t0 < budgetNs); n++) {
                    if (next[0] >= rest.size()) { finished = true; break; }
                    ItemStack tool = p.getInventory().getItemInMainHand();
                    if (tool.getType() != toolType) { stop[0] = "tool-changed"; finished = true; break; }
                    if (!toolCanTakeAnother(tool)) { stop[0] = "tool-durability"; finished = true; break; }
                    if (p.getFoodLevel() <= 0) { stop[0] = "hunger"; finished = true; break; }
                    Vein.P pos = rest.get(next[0]++);
                    Block b = w.getBlockAt(pos.x(), pos.y(), pos.z());
                    if (!g.equals(Vein.group(b.getType().getKey().getKey()).orElse(null))) continue; // changed meanwhile
                    if (p.breakBlock(b)) {
                        broken[0]++;
                        if (extra > 0) p.setExhaustion(p.getExhaustion() + extra);
                    }
                }
            } finally {
                busy = false;
                gather = null;
                xp[0] += xpPool;
                long took = System.nanoTime() - t0;
                maxBatchNs[0] = Math.max(maxBatchNs[0], took);
                batches.add(took);
            }
            if (next[0] >= rest.size()) finished = true;
            if (finished) {
                task.cancel();
                if (xp[0] > 0) {
                    int total = xp[0];
                    w.spawn(at, ExperienceOrb.class, o -> o.setExperience(total));
                }
                List<Long> sorted = batches.stream().sorted().toList();
                double median = sorted.isEmpty() ? 0 : sorted.get(sorted.size() / 2) / 1e6;
                record(p, g, rest.size() + 1, broken[0], stop[0], maxBatchNs[0] / 1e6);
                last = new LinkedHashMap<>(last);
                last.put("medianBatchMs", median);
                last.put("batches", batches.size());
            }
        }, 1, 1);
    }

    /** Item data components, not the material default: 26.x items can carry their own max damage. */
    static boolean toolCanTakeAnother(ItemStack tool) {
        if (tool.hasData(io.papermc.paper.datacomponent.DataComponentTypes.UNBREAKABLE)) return true;
        Integer max = tool.getData(io.papermc.paper.datacomponent.DataComponentTypes.MAX_DAMAGE);
        Integer dmg = tool.getData(io.papermc.paper.datacomponent.DataComponentTypes.DAMAGE);
        return Vein.toolCanTakeAnother(max == null ? 0 : max, dmg == null ? 0 : dmg);
    }

    /** Drops of our own breaks gather at the first block (so a tree's logs don't rain over the forest). */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onDrops(BlockDropItemEvent e) {
        if (!busy || gather == null) return;
        for (Item it : e.getItems()) it.teleport(gather);
    }

    private void record(Player p, Vein.Group g, int planned, int broken, String stop, double maxBatchMs) {
        Map<String, Object> l = new LinkedHashMap<>();
        l.put("player", p.getName());
        l.put("kind", g.kind().name());
        l.put("group", g.id());
        l.put("planned", planned);
        l.put("broken", broken);
        l.put("stop", stop);
        l.put("maxBatchMs", maxBatchMs);
        last = l;
        plugin.testHooks().log("SMPVEIN", l);
    }

    /** Material key, or null for blocks we must not touch or look at (unloaded chunk, outside world/border). */
    private String typeAt(World w, Vein.P p) {
        if (p.y() < w.getMinHeight() || p.y() >= w.getMaxHeight()) return null;
        if (!w.isChunkLoaded(p.x() >> 4, p.z() >> 4)) return null;
        if (!w.getWorldBorder().isInside(new Location(w, p.x() + 0.5, p.y(), p.z() + 0.5))) return null;
        if (plugin.placed().placed(w, p.x(), p.y(), p.z())) return null;      // player-placed: never part of a vein
        return w.getBlockAt(p.x(), p.y(), p.z()).getType().getKey().getKey();
    }

    /** Natural canopy: leaves that will decay (not placed by a player), or nether wart blocks/shroomlight for stems. */
    private boolean canopy(World w, Vein.P p, Vein.Group g) {
        if (typeAt(w, p) == null) return false;
        Block b = w.getBlockAt(p.x(), p.y(), p.z());
        if (g.id().endsWith("_stem"))
            return b.getType() == Material.NETHER_WART_BLOCK || b.getType() == Material.WARPED_WART_BLOCK || b.getType() == Material.SHROOMLIGHT;
        return b.getBlockData() instanceof Leaves l && !l.isPersistent();
    }
}
