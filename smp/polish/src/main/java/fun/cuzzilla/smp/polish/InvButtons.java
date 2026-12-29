package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.ItemMoves;
import fun.cuzzilla.smp.polish.core.ItemMoves.Slot;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.Tag;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.CraftingInventory;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The inventory buttons (QoL batch 4, docs/QOL4-PLAN.md § 6, 7, 3, 4): the client draws them (overlay SmpInvBar) and
 * sends a request on smp:qol; everything happens here, on the main thread, inside one message, on the player's OPEN
 * view: the window id (and for the cursor and grid movers the state id) must be the one the client's screen had, or
 * nothing happens. Each mover is a pure core/ItemMoves plan, and the item totals of every slot it touches are counted
 * before and after: a mismatch puts every slot back as it was (and is logged loudly). Never seen in tests; it's the
 * belt to the planner's braces.
 */
final class InvButtons implements Listener {
    static final int AREA_TOP = 0, AREA_MAIN = 1;
    static final int ROTATE = 0, SPREAD = 1, CLEAR = 2;

    private final SmpPolish plugin;
    /** The trash slot: per player, the last item they deleted (memory only: lost on disconnect and death). */
    private final Map<UUID, ItemStack> kept = new HashMap<>();
    private volatile Map<String, Object> lastOp = Map.of();

    InvButtons(SmpPolish plugin) {
        this.plugin = plugin;
        QolNet net = plugin.qolNet();
        net.on(QolNet.SORT, 5, (p, in) -> sort(p, in.readInt(), in.readByte()));
        net.on(QolNet.QUICK_STACK, 4, (p, in) -> quickStack(p, in.readInt()));
        net.on(QolNet.CRAFT, 9, (p, in) -> craft(p, in.readByte(), in.readInt(), in.readInt()));
        net.on(QolNet.TRASH, 12, (p, in) -> trash(p, in.readInt(), in.readInt(), in.readInt()));
        net.addFeatures(p -> (on(p, "sort-button") ? QolNet.F_SORT : 0) | (on(p, "quick-stack") ? QolNet.F_QUICK : 0)
                | (on(p, "craft-buttons") ? QolNet.F_CRAFT : 0) | (on(p, "trash") ? QolNet.F_TRASH : 0));
        TestHooks th = plugin.testHooks();
        th.state("inv-buttons", a -> lastOp);
        // the ledger counts players' inventories and cursors; the crafting grid buttons move items in and out of the
        // open crafting grid, so count what lies there too (world null = always counted, like an inventory)
        th.ledgerExtra(() -> {
            List<TestHooks.Held> out = new ArrayList<>();
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (!(p.getOpenInventory().getTopInventory() instanceof CraftingInventory ci)) continue;
                for (ItemStack it : ci.getMatrix()) if (it != null && !it.isEmpty()) out.add(new TestHooks.Held(null, 0, 0, 0, it));
            }
            return out;
        });
        th.state("trash-kept", a -> {
            Player p = Bukkit.getPlayerExact(a.trim());
            ItemStack it = p == null ? null : kept.get(p.getUniqueId());
            return it == null ? Map.of("kept", false)
                    : Map.of("kept", true, "type", it.getType().getKey().getKey(), "amount", it.getAmount());
        });
        th.state("grid", a -> {                                // the open crafting grid: [type:amount or null] + result
            Player p = Bukkit.getPlayerExact(a.trim());
            if (p == null || !(p.getOpenInventory().getTopInventory() instanceof CraftingInventory ci)) return Map.of("open", false);
            List<Object> g = new ArrayList<>();
            for (ItemStack it : ci.getMatrix()) g.add(it == null || it.isEmpty() ? null : it.getType().getKey().getKey() + ":" + it.getAmount());
            ItemStack r = ci.getResult();
            return Map.of("open", true, "grid", g, "result", r == null || r.isEmpty() ? "" : r.getType().getKey().getKey() + ":" + r.getAmount());
        });
        th.state("menu-ids", a -> {
            Player p = Bukkit.getPlayerExact(a.trim());
            int[] ids = p == null ? null : MenuIds.of(p, plugin.getLogger());
            return ids == null ? Map.of("ok", false) : Map.of("ok", true, "window", ids[0], "state", ids[1],
                    "type", p.getOpenInventory().getType().name());
        });
    }

    private boolean on(Player p, String feature) {
        return plugin.settings().on("qol4-client." + feature + ".enabled") && plugin.settings().play(p.getWorld())
                && (plugin.museum() == null || !plugin.museum().here(p.getWorld()));
    }

    /** The open view, if it is the one the client named (window id, and the state id when {@code state} isn't null). */
    private InventoryView view(Player p, int window, Integer state, String op) {
        int[] ids = MenuIds.of(p, plugin.getLogger());
        if (ids == null || ids[0] != window) {
            refuse(p, op, "window");
            return null;
        }
        if (state != null && ids[1] != state) {
            refuse(p, op, "state");
            p.updateInventory();                     // the client's screen was behind: show it the truth
            return null;
        }
        // chest shop menus (docs/CHEST-SHOPS-PLAN.md H-29) are button menus: no sort, stack, quick-stack or trash
        // there, not even on the player's own half (every tap in them is a shop request)
        if (p.getOpenInventory().getTopInventory().getHolder(false) instanceof ShopsApi.ShopScreen) {
            refuse(p, op, "shop-menu");
            return null;
        }
        return p.getOpenInventory();
    }

    private void refuse(Player p, String op, String why) {
        Map<String, Object> l = new LinkedHashMap<>();
        l.put("player", p.getName());
        l.put("op", op);
        l.put("refused", why);
        lastOp = l;
        plugin.testHooks().log("SMPINVBTN", l);
    }

    private void done(Player p, String op, Map<String, Object> extra) {
        Map<String, Object> l = new LinkedHashMap<>();
        l.put("player", p.getName());
        l.put("op", op);
        l.putAll(extra);
        lastOp = l;
        plugin.testHooks().log("SMPINVBTN", l);
    }

    // ------------------------------------------------------------------ 6. sort button

    void sort(Player p, int window, int area) {
        if (!on(p, "sort-button")) { refuse(p, "sort", "off"); return; }
        InventoryView v = view(p, window, null, "sort");
        if (v == null) return;
        List<Integer> slots = new ArrayList<>();
        Inventory inv;
        String what;
        if (area == AREA_TOP) {
            inv = v.getTopInventory();
            if (!Sorting.sortableTop(inv, p)) { refuse(p, "sort", "not-sortable"); return; }
            for (int i = 0; i < inv.getSize(); i++) slots.add(i);
            what = inv.getType().name();
        } else if (area == AREA_MAIN) {
            if (!(v.getBottomInventory() instanceof PlayerInventory pi) || !pi.equals(p.getInventory())) {
                refuse(p, "sort", "no-inventory");
                return;
            }
            inv = pi;
            for (int i = 9; i <= 35; i++) slots.add(i);
            what = "PLAYER";
        } else {
            refuse(p, "sort", "area");
            return;
        }
        boolean ok = plugin.sorting().sortNow(p, inv, slots, what, "button");
        if (ok) done(p, "sort", Map.of("inventory", what));
        else refuse(p, "sort", "gap");
    }

    /** Tells the client whether the container it just opened can be sorted (the sort button shows only then), and whether
     *  it is a button menu (a chest shop's: no inventory buttons, no mouse tweaks; the server refuses them there anyway). */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onOpen(InventoryOpenEvent e) {
        if (!(e.getPlayer() instanceof Player p) || !plugin.qolNet().helloed(p)) return;
        Inventory top = e.getInventory();
        Bukkit.getScheduler().runTask(plugin, () -> {          // the window id is assigned once the open went through
            if (!p.isOnline() || !p.getOpenInventory().getTopInventory().equals(top)) return;
            int[] ids = MenuIds.of(p, plugin.getLogger());
            if (ids == null) return;
            boolean buttons = top.getHolder(false) instanceof ShopsApi.ShopScreen;   // a shop menu: no inventory buttons
            boolean sortable = !buttons && on(p, "sort-button") && Sorting.sortableTop(top, p);
            plugin.qolNet().send(p, o -> {
                o.writeByte(1);
                o.writeInt(ids[0]);
                o.writeByte((sortable ? 1 : 0) | (buttons ? 2 : 0));
            });
            if (!sortable) return;
            if (!plugin.hints().seen(p, "inv-buttons")) plugin.hints().offerAfterScreen(p, "inv-buttons");
            else if (on(p, "mouse-tweaks")) plugin.hints().offerAfterScreen(p, "mouse-tweaks");   // a later chest (#9)
        });
    }

    // ------------------------------------------------------------------ kinds (isSimilar) for the planners

    /** Numbers item kinds: two stacks are one kind when ItemStack#isSimilar (same type, identical data). */
    private static final class Kinds {
        final List<ItemStack> reps = new ArrayList<>();

        int of(ItemStack it) {
            for (int k = 0; k < reps.size(); k++) if (reps.get(k).isSimilar(it)) return k;
            ItemStack r = it.clone();
            r.setAmount(1);
            reps.add(r);
            return reps.size() - 1;
        }

        Slot slot(ItemStack it) {
            if (it == null || it.isEmpty()) return null;
            return new Slot(of(it), it.getAmount(), Math.max(1, it.getMaxStackSize()));
        }

        ItemStack stack(Slot s) {
            if (s == null) return null;
            ItemStack it = reps.get(s.kind()).clone();
            it.setAmount(s.amount());
            return it;
        }
    }

    /** kind → total over real slots, by isSimilar (the after-check reads the inventories again, not the plan). */
    private static Map<Integer, Long> count(Kinds k, List<ItemStack> items) {
        Map<Integer, Long> t = new java.util.TreeMap<>();
        for (ItemStack it : items) if (it != null && !it.isEmpty()) t.merge(k.of(it), (long) it.getAmount(), Long::sum);
        return t;
    }

    /** A slot of some inventory (for writing plans back and restoring them). */
    private record Ref(Inventory inv, int index) {
        ItemStack get() {
            ItemStack it = inv.getItem(index);
            return it == null || it.isEmpty() ? null : it.clone();
        }
    }

    /** Writes a plan; then counts again and puts everything back if any item appeared or vanished. */
    private boolean apply(Player p, String op, Kinds k, List<Ref> refs, List<Slot> plan) {
        List<ItemStack> before = new ArrayList<>();
        for (Ref r : refs) before.add(r.get());
        Map<Integer, Long> t0 = count(k, before);
        for (int i = 0; i < refs.size(); i++) {
            ItemStack want = k.stack(plan.get(i)), now = before.get(i);
            if (same(want, now)) continue;
            refs.get(i).inv().setItem(refs.get(i).index(), want);
        }
        List<ItemStack> after = new ArrayList<>();
        for (Ref r : refs) after.add(r.get());
        if (count(k, after).equals(t0)) return true;
        for (int i = 0; i < refs.size(); i++) refs.get(i).inv().setItem(refs.get(i).index(), before.get(i));
        plugin.getLogger().severe("inventory button " + op + " for " + p.getName() + " would have changed the item totals: undone");
        plugin.testHooks().log("SMPINVBTN-UNDONE", Map.of("player", p.getName(), "op", op));
        return false;
    }

    private static boolean same(ItemStack a, ItemStack b) {
        if (a == null || b == null) return a == b;
        return a.getAmount() == b.getAmount() && a.isSimilar(b);
    }

    // ------------------------------------------------------------------ 7. quick-stack

    void quickStack(Player p, int window) {
        if (!on(p, "quick-stack")) { refuse(p, "quick-stack", "off"); return; }
        if (window != 0) { refuse(p, "quick-stack", "window"); return; }
        InventoryView v = view(p, 0, null, "quick-stack");
        if (v == null) return;
        if (p.getGameMode() == GameMode.SPECTATOR) { refuse(p, "quick-stack", "spectator"); return; }
        double radius = plugin.settings().merged().getDouble("qol4-client.quick-stack.radius", 6);
        List<Block> found = containersNear(p, radius);
        Kinds k = new Kinds();
        PlayerInventory pi = p.getInventory();
        List<Ref> srcRefs = new ArrayList<>();
        List<Slot> src = new ArrayList<>();
        for (int i = 9; i <= 35; i++) {
            srcRefs.add(new Ref(pi, i));
            src.add(k.slot(pi.getItem(i)));
        }
        List<List<Ref>> cRefs = new ArrayList<>();
        List<List<Slot>> cs = new ArrayList<>();
        List<Boolean> shulker = new ArrayList<>();
        for (Block b : found) {
            Inventory inv = ContainerAccess.inventory(b);
            List<Ref> rs = new ArrayList<>();
            List<Slot> ss = new ArrayList<>();
            for (int i = 0; i < inv.getSize(); i++) {
                rs.add(new Ref(inv, i));
                ss.add(k.slot(inv.getItem(i)));
            }
            cRefs.add(rs);
            cs.add(ss);
            shulker.add(inv.getType() == InventoryType.SHULKER_BOX);
        }
        ItemMoves.Stacked plan = ItemMoves.quickStack(src, cs,
                (c, kind) -> !(shulker.get(c) && Tag.SHULKER_BOXES.isTagged(k.reps.get(kind).getType()))
                        && k.reps.get(kind).getType().isItem());
        List<Ref> refs = new ArrayList<>(srcRefs);
        List<Slot> out = new ArrayList<>(plan.source());
        for (int c = 0; c < cs.size(); c++) {
            refs.addAll(cRefs.get(c));
            out.addAll(plan.containers().get(c));
        }
        int stacks = plan.stacksMoved(), chests = plan.containersFilled();
        if (stacks == 0) {
            plugin.messenger().send(p, "qol-quick-stack-none", Messenger.Channel.ACTIONBAR);
            done(p, "quick-stack", Map.of("stacks", 0, "chests", 0, "near", found.size()));
            return;
        }
        if (!apply(p, "quick-stack", k, refs, out)) return;
        for (int c = 0; c < found.size(); c++) {
            if (plan.itemsInto()[c] == 0) continue;
            Location at = found.get(c).getLocation().add(0.5, 1.05, 0.5);
            p.spawnParticle(Particle.HAPPY_VILLAGER, at, 6, 0.3, 0.1, 0.3, 0);
        }
        p.playSound(p.getLocation(), Sound.ITEM_BUNDLE_INSERT, 0.7f, 1.1f);
        plugin.messenger().send(p, "qol-quick-stack", Messenger.Channel.ACTIONBAR,
                Placeholder.unparsed("stacks", String.valueOf(stacks)), Placeholder.unparsed("s", stacks == 1 ? "" : "s"),
                Placeholder.unparsed("chests", String.valueOf(chests)), Placeholder.unparsed("cs", chests == 1 ? "" : "s"));
        long items = 0;
        for (int x : plan.itemsInto()) items += x;
        done(p, "quick-stack", Map.of("stacks", stacks, "chests", chests, "items", items, "near", found.size()));
    }

    /** Containers the player could open within the radius (eye to block centre), nearest first; a double chest once,
     *  none that someone has open right now. */
    private List<Block> containersNear(Player p, double radius) {
        Location eye = p.getEyeLocation();
        int r = (int) Math.ceil(radius);
        List<Block> out = new ArrayList<>();
        Set<Block> seen = new HashSet<>();
        for (int dx = -r; dx <= r; dx++) {
            for (int dy = -r; dy <= r; dy++) {
                for (int dz = -r; dz <= r; dz++) {
                    Block b = eye.getBlock().getRelative(dx, dy, dz);
                    if (!ContainerAccess.isKind(b.getType()) || seen.contains(b)) continue;
                    if (b.getLocation().add(0.5, 0.5, 0.5).distance(eye) > radius + 0.5) continue;
                    List<Block> halves = ContainerAccess.halves(b);
                    seen.addAll(halves);
                    if (!plugin.containerAccess().canOpen(p, b)) continue;
                    Inventory inv = ContainerAccess.inventory(b);
                    if (inv == null || !inv.getViewers().isEmpty()) continue;
                    out.add(b);
                }
            }
        }
        out.sort(Comparator.comparingDouble(b -> b.getLocation().add(0.5, 0.5, 0.5).distanceSquared(eye)));
        return out;
    }

    // ------------------------------------------------------------------ 3. crafting grid buttons

    void craft(Player p, int op, int window, int state) {
        String name = op == ROTATE ? "rotate" : op == SPREAD ? "spread" : op == CLEAR ? "clear" : "craft?";
        if (!on(p, "craft-buttons")) { refuse(p, name, "off"); return; }
        if (op < ROTATE || op > CLEAR) { refuse(p, name, "op"); return; }
        InventoryView v = view(p, window, state, name);
        if (v == null) return;
        if (!(v.getTopInventory() instanceof CraftingInventory ci)
                || (v.getType() != InventoryType.CRAFTING && v.getType() != InventoryType.WORKBENCH)) {
            refuse(p, name, "not-crafting");
            return;
        }
        if (!v.getCursor().isEmpty()) { refuse(p, name, "cursor"); return; }
        if (p.getGameMode() == GameMode.SPECTATOR) { refuse(p, name, "spectator"); return; }
        int size = ci.getMatrix().length;
        int w = size == 9 ? 3 : size == 4 ? 2 : 0;
        if (w == 0) { refuse(p, name, "grid"); return; }
        Kinds k = new Kinds();
        List<Ref> refs = new ArrayList<>();
        List<Slot> grid = new ArrayList<>();
        // the matrix is slots 1..size of a crafting inventory (0 = the result)
        for (int i = 0; i < size; i++) {
            refs.add(new Ref(ci, i + 1));
            grid.add(k.slot(ci.getItem(i + 1)));
        }
        List<Slot> out;
        if (op == ROTATE) {
            out = new ArrayList<>(ItemMoves.rotate(grid, w));
        } else if (op == SPREAD) {
            out = new ArrayList<>(ItemMoves.spread(grid));
        } else {
            PlayerInventory pi = p.getInventory();
            List<Slot> inv = new ArrayList<>();
            for (int i : shiftOrder()) {                        // like a shift-click out of the grid: main, then hotbar
                refs.add(new Ref(pi, i));
                inv.add(k.slot(pi.getItem(i)));
            }
            ItemMoves.Moved m = ItemMoves.clear(grid, inv);
            out = new ArrayList<>(m.grid());
            out.addAll(m.inv());
        }
        boolean changed = false;
        for (int i = 0; i < refs.size(); i++) {
            ItemStack now = refs.get(i).get();
            if (!same(k.stack(out.get(i)), now)) { changed = true; break; }
        }
        if (!changed) { done(p, name, Map.of("changed", false)); return; }
        if (!apply(p, name, k, refs, out)) return;
        p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.3f, op == CLEAR ? 1.2f : 1.5f);
        done(p, name, Map.of("changed", true, "grid", w + "x" + w));
    }

    private static int[] shiftOrder() {
        int[] o = new int[36];
        for (int i = 0; i < 27; i++) o[i] = 9 + i;
        for (int i = 0; i < 9; i++) o[27 + i] = i;
        return o;
    }

    // ------------------------------------------------------------------ 4. trash slot + undo

    /** TRASHED results: the slot now holds what this request deleted / is empty / nothing changed (refused). */
    static final int T_DELETED = 1, T_EMPTY = 0, T_UNCHANGED = 2;

    void trash(Player p, int window, int state, int seq) {
        String why = !on(p, "trash") ? "off" : window != 0 ? "window"
                : p.getGameMode() != GameMode.SURVIVAL && p.getGameMode() != GameMode.ADVENTURE ? "mode" : null;
        InventoryView v = why == null ? view(p, 0, state, "trash") : null;
        if (why == null && v != null && v.getType() != InventoryType.CRAFTING) why = "not-inventory";
        if (why != null || v == null) {
            if (why != null) refuse(p, "trash", why);
            p.updateInventory();                     // the client may have emptied its cursor already: give it back
            reply(p, seq, T_UNCHANGED);
            return;
        }
        ItemStack cursor = v.getCursor();
        int result;
        if (cursor != null && !cursor.isEmpty()) {
            ItemStack gone = cursor.clone();
            v.setCursor(null);
            kept.put(p.getUniqueId(), gone);
            p.playSound(p.getLocation(), Sound.BLOCK_LAVA_EXTINGUISH, 0.25f, 1.8f);
            done(p, "trash", Map.of("deleted", gone.getType().getKey().getKey(), "amount", gone.getAmount()));
            plugin.hints().offerChat(p, "trash", "hint-trash");             // (at once: it is about the slot in front of them)
            result = T_DELETED;
        } else {
            ItemStack back = kept.remove(p.getUniqueId());
            if (back != null) {
                v.setCursor(back);
                done(p, "undo", Map.of("restored", back.getType().getKey().getKey(), "amount", back.getAmount()));
                result = T_EMPTY;
            } else {
                refuse(p, "undo", "empty");
                result = T_UNCHANGED;
            }
        }
        p.updateInventory();
        reply(p, seq, result);
    }

    private void reply(Player p, int seq, int result) {
        plugin.qolNet().send(p, o -> {
            o.writeByte(2);
            o.writeInt(seq);
            o.writeByte(result);
        });
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onDeath(PlayerDeathEvent e) {
        if (kept.remove(e.getPlayer().getUniqueId()) != null) reply(e.getPlayer(), -1, T_EMPTY);
    }

    @EventHandler
    void onQuit(PlayerQuitEvent e) {
        kept.remove(e.getPlayer().getUniqueId());
    }
}
