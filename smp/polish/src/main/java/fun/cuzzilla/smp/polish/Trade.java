package fun.cuzzilla.smp.polish;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.tree.LiteralCommandNode;
import fun.cuzzilla.smp.polish.core.TradeBook;
import fun.cuzzilla.smp.polish.core.TradeFlow;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

import static com.mojang.brigadier.Command.SINGLE_SUCCESS;

/**
 * /trade (owner, batch 2): {@code /trade <player>} from anywhere sends a clickable request (60 s); the other side
 * {@code /trade accept|deny <player>}. Each player gets a 6-row screen: their own 4×4 offer on the left (editable),
 * the partner's offer mirrored on the right (read-only), a ready button bottom-left, the partner's state
 * bottom-right, the countdown in the middle. Both ready → countdown; any change resets it (core/TradeFlow).
 * <p>
 * Safety: everything runs on the main thread. What lies on a trade screen is also written into its owner's own data (their
 * "tray"), so a save plus a crash doesn't lose it; the swap itself is core/TradeBook's (trades.yml: both sides or neither,
 * whenever the server dies). What doesn't fit waits in the receiver's tray until there is room. Closing, quitting, dying or
 * changing world cancels and returns each offer to its owner, exactly once (TradeFlow.settle()).
 */
final class Trade implements Listener {
    static final int[] OFFER = {0, 1, 2, 3, 9, 10, 11, 12, 18, 19, 20, 21, 27, 28, 29, 30};
    static final int[] MIRROR = {5, 6, 7, 8, 14, 15, 16, 17, 23, 24, 25, 26, 32, 33, 34, 35};
    static final int READY = 45, STATUS = 49, PARTNER = 53;

    static final class Side implements InventoryHolder {
        final Session s;
        final boolean a;
        Inventory inv;
        Side(Session s, boolean a) { this.s = s; this.a = a; }
        @Override public Inventory getInventory() { return inv; }
    }

    static final class Session {
        final UUID a, b;
        final TradeFlow flow;
        Side sideA, sideB;
        Session(UUID a, UUID b, int ticks) { this.a = a; this.b = b; this.flow = new TradeFlow(ticks); }
        Side side(boolean isA) { return isA ? sideA : sideB; }
    }

    record Request(UUID from, UUID to, long at) {}

    private final SmpPolish plugin;
    private final Map<UUID, Session> sessions = new HashMap<>();
    private final Map<UUID, Request> requests = new ConcurrentHashMap<>(); // keyed by receiver
    private static final long REQUEST_GAP_MS = 10_000;
    private final Map<UUID, Long> lastRequest = new ConcurrentHashMap<>();
    private volatile Map<String, Object> last = Map.of();

    private final NamespacedKey seqKey, trayKey;
    private final File file, playerDir;
    private TradeBook<ItemStack> book;                          // null: trades.yml can't be read, no trading

    Trade(SmpPolish plugin) {
        this.plugin = plugin;
        this.seqKey = new NamespacedKey(plugin, "trade-seq");
        this.trayKey = new NamespacedKey(plugin, "trade-tray");
        this.file = new File(plugin.getDataFolder(), "trades.yml");
        this.playerDir = ShopFiles.playerData(Shops.levelOf(Bukkit.getWorlds().get(0).getWorldFolder()));
        load();
        Bukkit.getScheduler().runTaskTimer(plugin, this::unfinished, 100, 100);
        Bukkit.getScheduler().runTaskTimer(plugin, () -> { for (Player p : Bukkit.getOnlinePlayers()) if (!sessions.containsKey(p.getUniqueId())) handOut(p); }, 20, 20);
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 1, 1);
        Bukkit.getScheduler().runTaskTimer(plugin, this::nearbyHint, 100, 100);
        plugin.testHooks().state("trade", a -> {
            Map<String, Object> m = new LinkedHashMap<>(last);
            m.put("sessions", new java.util.HashSet<>(sessions.values()).size());
            m.put("requests", requests.size());
            m.put("traysMatch", sessions.values().stream().allMatch(s -> matches(s, true) && matches(s, false)));
            return m;
        });
        plugin.testHooks().state("trade-crash", a -> { stopAt = a.trim(); return Map.of("at", stopAt); });
        // the server stands still for a moment: what players do meanwhile then arrives in one and the same tick
        plugin.testHooks().state("trade-stall", a -> {
            long ms = Long.parseLong(a.trim());
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                long end = System.nanoTime() + ms * 1_000_000L, left;      // (a packet that comes in ends a park early)
                while ((left = end - System.nanoTime()) > 0) java.util.concurrent.locks.LockSupport.parkNanos(left);
            }, 2);
            return Map.of("ms", ms);
        });
        plugin.testHooks().state("trade-cost", this::cost);
        plugin.testHooks().ledgerExtra(() -> {
            List<TestHooks.Held> all = new ArrayList<>();
            for (Session s : new java.util.HashSet<>(sessions.values()))
                for (Side sd : new Side[]{s.sideA, s.sideB})
                    if (sd != null) for (int slot : OFFER) {
                        ItemStack it = sd.inv.getItem(slot);
                        if (it != null && !it.isEmpty()) all.add(new TestHooks.Held(null, 0, 0, 0, it));
                    }
            for (Player p : Bukkit.getOnlinePlayers())          // (in an open trade the tray is only a copy of the screen)
                if (!sessions.containsKey(p.getUniqueId())) for (ItemStack it : tray(p)) all.add(new TestHooks.Held(null, 0, 0, 0, it));
            return all;
        });
    }

    private String stopAt = "";

    // ------------------------------------------------------------------ the journal and the trays
    private void load() {
        SafeYaml.Loaded l = SafeYaml.load(file, plugin.getLogger());
        if (!l.broken()) try {
            book = new TradeBook<>(TradeFile.entries(l.yaml()), open -> SafeYaml.save(TradeFile.yaml(open), file),
                    u -> ShopFiles.savedPseq(playerDir, u, seqKey.toString()), this::alert, this::point);
            return;
        } catch (RuntimeException e) {
            plugin.getLogger().log(Level.SEVERE, "trades.yml", e);
        }
        alert("trading is OFF: trades.yml can't be read (nothing is written over it)");
    }

    private void alert(String text) {
        plugin.getLogger().severe(text);
        plugin.relay().admin(text.length() > 300 ? text.substring(0, 300) + "… (all of it is in the server log)" : text);
        plugin.testHooks().log("SMPTRADE", Map.of("event", "alert", "text", text));
    }

    /** Test server only ({@code state trade-crash <point>}): the main thread stops at this step, the test then kills the server. */
    private void point(TradeBook.Point p) {
        if (!p.name().equals(stopAt)) return;
        plugin.testHooks().log("SMPTRADECRASH", Map.of("point", p.name()));
        while (true) java.util.concurrent.locks.LockSupport.parkNanos(1_000_000_000L);
    }

    private List<ItemStack> tray(Player p) {
        byte[] b = p.getPersistentDataContainer().get(trayKey, PersistentDataType.BYTE_ARRAY);
        return b == null ? List.of() : List.of(ItemStack.deserializeItemsFromBytes(b));
    }

    private void tray(Player p, List<ItemStack> items) {
        if (items.isEmpty()) p.getPersistentDataContainer().remove(trayKey);
        else p.getPersistentDataContainer().set(trayKey, PersistentDataType.BYTE_ARRAY, ItemStack.serializeItemsAsBytes(items));
    }

    private boolean matches(Session s, boolean a) {
        Player p = Bukkit.getPlayer(a ? s.a : s.b);
        return p != null && tray(p).equals(offer(s.side(a)));
    }

    /** Somebody else is about to save this player: in an open trade the note of their offer may be a click old. */
    void fresh(Player p) {
        Session s = sessions.get(p.getUniqueId());
        if (s != null && !s.flow.settled()) remember(s);
    }

    /** Test server only: what a full swap and one click cost, two players with 16 full shulker boxes each ({@code <a> <b> <times>}). */
    private Map<String, Object> cost(String args) {
        String[] w = args.trim().split(" ");
        Player pa = Bukkit.getPlayerExact(w[0]), pb = Bukkit.getPlayerExact(w[1]);
        int n = Integer.parseInt(w[2]);
        ItemStack box = new ItemStack(Material.SHULKER_BOX);
        var meta = (org.bukkit.inventory.meta.BlockStateMeta) box.getItemMeta();
        var state = (org.bukkit.block.ShulkerBox) meta.getBlockState();
        for (int i = 0; i < 27; i++) {
            ItemStack pick = new ItemStack(Material.DIAMOND_PICKAXE);
            pick.addUnsafeEnchantment(org.bukkit.enchantments.Enchantment.EFFICIENCY, 5);
            pick.addUnsafeEnchantment(org.bukkit.enchantments.Enchantment.UNBREAKING, 3);
            state.getInventory().setItem(i, pick);
        }
        meta.setBlockState(state);
        box.setItemMeta(meta);
        List<ItemStack> all = java.util.Collections.nCopies(16, box);
        double[] swap = new double[n], click = new double[n];
        for (int i = 0; i < n; i++) {
            pa.getInventory().clear();
            pb.getInventory().clear();
            long t = System.nanoTime();
            tray(pa, all);
            tray(pb, all);
            click[i] = (System.nanoTime() - t) / 1e6;
            t = System.nanoTime();
            if (book.trade(new Port(pa), new Port(pb)) != TradeBook.Result.YES) return Map.of("failed", i);
            swap[i] = (System.nanoTime() - t) / 1e6;
        }
        java.util.Arrays.sort(swap);
        java.util.Arrays.sort(click);
        return Map.of("swapMedian", swap[n / 2], "swapMax", swap[n - 1], "clickMedian", click[n / 2], "clickMax", click[n - 1], "times", n);
    }

    /**
     * What is in the tray goes into the inventory, as far as there is room; the rest stays in it. Not while trades.yml can't be read: it
     * may say that these things are the partner's by now.
     */
    private void handOut(Player p) {
        if (book == null || p.isDead() || !p.getPersistentDataContainer().has(trayKey) || !plugin.settings().play(p.getWorld())) return;
        List<ItemStack> all = tray(p), rest = give(p, all);
        if (count(rest) == count(all)) return;
        tray(p, rest);
        if (!rest.isEmpty()) say(p, "trade-rest");
    }

    private static int count(List<ItemStack> l) { return l.stream().mapToInt(ItemStack::getAmount).sum(); }

    /** An open trade writes both offers into their owners' data, so whatever saves a player now saves their offer too. */
    private void remember(Session s) {
        for (boolean a : new boolean[]{true, false}) {
            Player p = Bukkit.getPlayer(a ? s.a : s.b);
            if (p != null) tray(p, offer(s.side(a)));
        }
    }

    /** A crash left a trade open for them, or an offer on a screen that is gone. First of all: nothing else has touched their things yet. */
    @EventHandler(priority = EventPriority.LOWEST)
    void onJoin(PlayerJoinEvent e) {
        if (book != null && book.join(new Port(e.getPlayer(), true))) plugin.testHooks().log("SMPTRADE", Map.of("event", "finished", "player", e.getPlayer().getName()));
        if (book == null && e.getPlayer().getPersistentDataContainer().has(trayKey)) say(e.getPlayer(), "trade-held");
        handOut(e.getPlayer());
    }

    /** A save that didn't land is made up for. Nothing to do in all but the rarest case. */
    private void unfinished() {
        if (book == null || book.open().isEmpty()) return;
        for (Player p : Bukkit.getOnlinePlayers()) if (book.unsaved(new Port(p))) p.saveData();
        book.close();
    }

    private final class Port implements TradeBook.Port<ItemStack> {
        final Player p;
        final boolean toTray;                                   // joining: they may be dead or in another world, handOut() knows
        Port(Player p) { this(p, false); }
        Port(Player p, boolean toTray) { this.p = p; this.toTray = toTray; }
        @Override public UUID id() { return p.getUniqueId(); }
        @Override public long seq() { return p.getPersistentDataContainer().getOrDefault(seqKey, PersistentDataType.LONG, 0L); }
        @Override public void setSeq(long v) { p.getPersistentDataContainer().set(seqKey, PersistentDataType.LONG, v); }
        @Override public List<ItemStack> tray() { return Trade.this.tray(p); }
        @Override public void setTray(List<ItemStack> items) { Trade.this.tray(p, items); }
        @Override public List<ItemStack> give(List<ItemStack> items) { return toTray ? items : Trade.give(p, items); }
        @Override public void save() { p.saveData(); }
    }

    private boolean on(Player p) {
        return plugin.settings().on("trade.enabled") && plugin.settings().play(p.getWorld());
    }

    private void say(Player p, String key, Object... kv) {
        var r = new ArrayList<net.kyori.adventure.text.minimessage.tag.resolver.TagResolver>();
        for (int i = 0; i + 1 < kv.length; i += 2) r.add(Placeholder.unparsed((String) kv[i], String.valueOf(kv[i + 1])));
        plugin.messenger().send(p, key, Messenger.Channel.CHAT, r.toArray(new net.kyori.adventure.text.minimessage.tag.resolver.TagResolver[0]));
    }

    // ------------------------------------------------------------------ /trade
    LiteralCommandNode<CommandSourceStack> node() {
        return Commands.literal("trade")
                .requires(s -> s.getSender().hasPermission("smppolish.trade") && s.getExecutor() instanceof Player)
                .executes(c -> { say((Player) c.getSource().getExecutor(), "trade-usage"); return SINGLE_SUCCESS; })
                .then(Commands.literal("accept").then(Commands.argument("player", StringArgumentType.word())
                        .executes(c -> accept((Player) c.getSource().getExecutor(), StringArgumentType.getString(c, "player")))))
                .then(Commands.literal("deny").then(Commands.argument("player", StringArgumentType.word())
                        .executes(c -> deny((Player) c.getSource().getExecutor(), StringArgumentType.getString(c, "player")))))
                .then(Commands.argument("player", StringArgumentType.word())
                        .suggests((c, b) -> {
                            for (Player p : Bukkit.getOnlinePlayers()) if (!p.equals(c.getSource().getExecutor())) b.suggest(p.getName());
                            return b.buildFuture();
                        })
                        .executes(c -> request((Player) c.getSource().getExecutor(), StringArgumentType.getString(c, "player"))))
                .build();
    }

    private long requestMs() { return plugin.settings().merged().getLong("trade.request-seconds") * 1000L; }

    private int request(Player from, String name) {
        if (!on(from)) { say(from, "trade-off"); return 0; }
        Player to = Bukkit.getPlayerExact(name);
        if (to == null) { say(from, "trade-offline", "name", name); return 0; }
        if (to.equals(from)) { say(from, "trade-self"); return 0; }
        if (sessions.containsKey(from.getUniqueId()) || sessions.containsKey(to.getUniqueId())) { say(from, "trade-busy", "name", to.getName()); return 0; }
        if (!on(to)) { say(from, "trade-off"); return 0; }
        if (inFight(from, from) || inFight(to, from)) return 0;
        if (waiting(from, from) || waiting(to, from)) return 0;
        long now = plugin.clock().millis();
        Long last = lastRequest.get(from.getUniqueId());
        if (last != null && now - last < REQUEST_GAP_MS) { say(from, "trade-slow"); return 0; }   // no request spam
        lastRequest.put(from.getUniqueId(), now);
        requests.put(to.getUniqueId(), new Request(from.getUniqueId(), to.getUniqueId(), plugin.clock().millis()));
        say(from, "trade-request-sent", "name", to.getName(), "seconds", requestMs() / 1000);
        say(to, "trade-request", "name", from.getName(), "seconds", requestMs() / 1000);
        plugin.testHooks().log("SMPTRADE", Map.of("event", "requested", "from", from.getName(), "to", to.getName()));
        return SINGLE_SUCCESS;
    }

    /** The combat tag (owner, 2026-12-06): no trading loot away mid-fight. Tells `tell` why. */
    private boolean inFight(Player who, Player tell) {
        long left = plugin.vault().tagLeft(who);
        if (left <= 0) return false;
        plugin.messenger().send(tell, "trade-combat", Messenger.Channel.CHAT,
                Placeholder.unparsed("time", fun.cuzzilla.smp.polish.core.GraveRules.mmss(left)));
        return true;
    }

    /** No new trade while something of the last one waits for room in the inventory, or for a save. */
    private boolean waiting(Player who, Player tell) {
        if (book == null) { say(tell, "trade-not-now"); return true; }
        if (!book.busy(who.getUniqueId()) && !who.getPersistentDataContainer().has(trayKey)) return false;
        say(tell, who == tell ? "trade-rest" : "trade-not-now");
        return true;
    }

    /** A fight starting cancels an open trade (each offer goes back to its owner). */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onPvp(org.bukkit.event.entity.EntityDamageByEntityEvent e) {
        if (!(e.getEntity() instanceof Player victim)) return;
        Player attacker = e.getDamager() instanceof Player a ? a
                : e.getDamager() instanceof org.bukkit.entity.Projectile pr && pr.getShooter() instanceof Player s ? s : null;
        if (attacker == null || attacker.equals(victim)) return;
        for (Player p : List.of(victim, attacker)) {
            Session s = sessions.get(p.getUniqueId());
            if (s != null) cancel(s, p.getName());
        }
    }

    private Request pending(Player to, String fromName) {
        Request r = requests.get(to.getUniqueId());
        Player from = Bukkit.getPlayerExact(fromName);
        if (r == null || from == null || !r.from().equals(from.getUniqueId())) return null;
        if (plugin.clock().millis() - r.at() > requestMs()) { requests.remove(to.getUniqueId()); return null; }
        return r;
    }

    private int deny(Player to, String fromName) {
        Request r = pending(to, fromName);
        if (r == null) { say(to, "trade-no-request", "name", fromName); return 0; }
        requests.remove(to.getUniqueId());
        Player from = Bukkit.getPlayer(r.from());
        if (from != null) say(from, "trade-denied", "name", to.getName());
        return SINGLE_SUCCESS;
    }

    private int accept(Player to, String fromName) {
        Request r = pending(to, fromName);
        if (r == null) { say(to, "trade-no-request", "name", fromName); return 0; }
        requests.remove(to.getUniqueId());
        Player from = Bukkit.getPlayer(r.from());
        if (from == null || !on(from) || !on(to)) { say(to, "trade-offline", "name", fromName); return 0; }
        if (sessions.containsKey(from.getUniqueId()) || sessions.containsKey(to.getUniqueId())) { say(to, "trade-busy", "name", fromName); return 0; }
        if (inFight(from, to) || inFight(to, to)) return 0;
        if (waiting(from, to) || waiting(to, to)) return 0;
        int ticks = Math.max(1, plugin.settings().merged().getInt("trade.countdown-seconds") * 20);
        Session s = new Session(from.getUniqueId(), to.getUniqueId(), ticks);
        s.sideA = screen(s, true, to.getName());
        s.sideB = screen(s, false, from.getName());
        sessions.put(s.a, s);
        sessions.put(s.b, s);
        refresh(s);
        from.openInventory(s.sideA.inv);
        to.openInventory(s.sideB.inv);
        plugin.testHooks().log("SMPTRADE", Map.of("event", "opened", "a", from.getName(), "b", to.getName()));
        return SINGLE_SUCCESS;
    }

    private Side screen(Session s, boolean a, String partner) {
        Side sd = new Side(s, a);
        Component title = plugin.messenger().render("trade-title", Messenger.Channel.ACTIONBAR, Placeholder.unparsed("name", partner));
        sd.inv = Bukkit.createInventory(sd, 54, title == null ? Component.text("trade") : title);
        ItemStack pane = named(Material.BLACK_STAINED_GLASS_PANE, " ");
        for (int i = 0; i < 54; i++) if (!isOffer(i) && !isMirror(i)) sd.inv.setItem(i, pane);
        return sd;
    }

    private static boolean isOffer(int slot) { for (int s : OFFER) if (s == slot) return true; return false; }
    private static boolean isMirror(int slot) { for (int s : MIRROR) if (s == slot) return true; return false; }

    private ItemStack named(Material m, String text) {
        ItemStack it = new ItemStack(m);
        var meta = it.getItemMeta();
        meta.displayName(Component.text(text).decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false));
        it.setItemMeta(meta);
        return it;
    }

    /** Mirrors each offer into the partner's screen and redraws the buttons. */
    private void refresh(Session s) {
        for (boolean a : new boolean[]{true, false}) {
            Side me = s.side(a), other = s.side(!a);
            for (int i = 0; i < OFFER.length; i++) {
                ItemStack it = other.inv.getItem(OFFER[i]);
                me.inv.setItem(MIRROR[i], it == null ? null : it.clone());
            }
            me.inv.setItem(READY, named(s.flow.ready(a) ? Material.LIME_DYE : Material.GRAY_DYE,
                    s.flow.ready(a) ? "ready (click to undo)" : "click when ready"));
            me.inv.setItem(PARTNER, named(s.flow.ready(!a) ? Material.LIME_DYE : Material.GRAY_DYE,
                    s.flow.ready(!a) ? "they're ready" : "they're not ready"));
            int left = s.flow.ticksLeft();
            me.inv.setItem(STATUS, left > 0 ? named(Material.CLOCK, "trading in " + ((left + 19) / 20) + "…")
                    : named(Material.PAPER, "both click ready, then wait 3 s"));
        }
    }

    // ------------------------------------------------------------------ the screens
    @EventHandler(priority = EventPriority.HIGHEST)
    void onClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder(false) instanceof Side sd) || !(e.getWhoClicked() instanceof Player p)) return;
        Session s = sd.s;
        if (s.flow.settled()) { e.setCancelled(true); return; }
        Inventory top = e.getView().getTopInventory();
        boolean inTop = e.getClickedInventory() != null && e.getClickedInventory().equals(top);
        if (inTop) {
            int slot = e.getSlot();
            if (slot == READY) {
                e.setCancelled(true);
                s.flow.toggleReady(sd.a);
                p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.4f, s.flow.ready(sd.a) ? 1.4f : 0.9f);
                refresh(s);
                return;
            }
            if (!isOffer(slot)) { e.setCancelled(true); return; }
            if (e.getAction() == InventoryAction.COLLECT_TO_CURSOR) { e.setCancelled(true); return; } // would pull from the mirror
        } else {
            if (e.getAction() == InventoryAction.COLLECT_TO_CURSOR) { e.setCancelled(true); return; }
            if (e.getAction() == InventoryAction.MOVE_TO_OTHER_INVENTORY) {
                // shift-click from your inventory: into your OWN offer only (vanilla would fill any top slot)
                e.setCancelled(true);
                ItemStack it = e.getCurrentItem();
                if (it == null || it.isEmpty()) return;
                ItemStack rest = moveIntoOffer(top, it.clone());
                e.getClickedInventory().setItem(e.getSlot(), rest);
            }
        }
        // reset NOW, not next tick: the countdown's last tick runs before next-tick tasks, so an offer swapped in at
        // the last moment would otherwise execute before the partner ever saw it (audit DUPE-5)
        if (!e.isCancelled() || e.getAction() == InventoryAction.MOVE_TO_OTHER_INVENTORY) s.flow.changed();
        Bukkit.getScheduler().runTask(plugin, () -> changed(s));
    }

    /** Adds to the offer slots (stacking first), returns what didn't fit (or null). */
    private static ItemStack moveIntoOffer(Inventory top, ItemStack it) {
        for (int slot : OFFER) {
            ItemStack cur = top.getItem(slot);
            if (cur != null && cur.isSimilar(it) && cur.getAmount() < cur.getMaxStackSize()) {
                int n = Math.min(it.getAmount(), cur.getMaxStackSize() - cur.getAmount());
                cur.setAmount(cur.getAmount() + n);
                it.setAmount(it.getAmount() - n);
                if (it.getAmount() <= 0) return null;
            }
        }
        for (int slot : OFFER) {
            ItemStack cur = top.getItem(slot);
            if (cur == null || cur.isEmpty()) { top.setItem(slot, it); return null; }
        }
        return it;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    void onDrag(InventoryDragEvent e) {
        if (!(e.getView().getTopInventory().getHolder(false) instanceof Side sd)) return;
        plugin.testHooks().log("SMPTRADE", Map.of("event", "drag", "player", e.getWhoClicked().getName(), "over", sd.s.flow.settled()));
        if (sd.s.flow.settled()) { e.setCancelled(true); return; }   // over, the screen closes next tick: whatever lands in it is lost
        int top = e.getView().getTopInventory().getSize();
        for (int raw : e.getRawSlots()) if (raw < top && !isOffer(raw)) { e.setCancelled(true); return; }
        sd.s.flow.changed();                     // now, not next tick (see onClick)
        Bukkit.getScheduler().runTask(plugin, () -> changed(sd.s));
    }

    private void changed(Session s) {
        if (s.flow.settled()) return;
        s.flow.changed();
        remember(s);
        refresh(s);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onClose(InventoryCloseEvent e) {
        if (e.getInventory().getHolder(false) instanceof Side sd) cancel(sd.s, e.getPlayer().getName());
    }

    @EventHandler void onQuit(PlayerQuitEvent e) { Session s = sessions.get(e.getPlayer().getUniqueId()); if (s != null) cancel(s, e.getPlayer().getName()); requests.remove(e.getPlayer().getUniqueId()); }
    /** Dying mid-trade: the drop list is already built, so the dead player's offer goes into the drops (→ grave). */
    @EventHandler(priority = EventPriority.LOWEST)
    void onDeath(PlayerDeathEvent e) {
        Session s = sessions.get(e.getEntity().getUniqueId());
        if (s != null) cancel(s, e.getEntity().getName(), e.getEntity().getUniqueId(), e.getDrops());
        else if (book != null && !e.getKeepInventory()) {       // what was still waiting for room
            e.getDrops().addAll(tray(e.getEntity()));
            tray(e.getEntity(), List.of());
        }
    }
    @EventHandler void onWorld(PlayerChangedWorldEvent e) { Session s = sessions.get(e.getPlayer().getUniqueId()); if (s != null) cancel(s, e.getPlayer().getName()); }

    /** Each offer goes back to its owner, exactly once; both screens close. */
    private void cancel(Session s, String by) {
        cancel(s, by, null, null);
    }

    private void cancel(Session s, String by, UUID dead, List<ItemStack> deathDrops) {
        if (!s.flow.settle()) return;
        Map<Boolean, List<ItemStack>> back = new HashMap<>();
        for (boolean a : new boolean[]{true, false}) back.put(a, takeOffer(s.side(a)));
        end(s);
        for (boolean a : new boolean[]{true, false}) {
            UUID u = a ? s.a : s.b;
            Player p = Bukkit.getPlayer(u);
            if (p != null) tray(p, List.of());
            if (u.equals(dead) && deathDrops != null) deathDrops.addAll(back.get(a));
            else if (p != null) handBack(p, back.get(a));
            else dropAtLastKnown(u, back.get(a));
            if (p != null) say(p, "trade-cancelled", "name", by);
        }
        plugin.testHooks().log("SMPTRADE", Map.of("event", "cancelled", "by", by));
    }

    /** Back to its owner; what doesn't fit any more waits in their tray. */
    private void handBack(Player p, List<ItemStack> items) { tray(p, give(p, items)); }

    private void execute(Session s) {
        Player pa = Bukkit.getPlayer(s.a), pb = Bukkit.getPlayer(s.b);
        List<ItemStack> fromA = takeOffer(s.sideA), fromB = takeOffer(s.sideB);
        // closed before anything is saved: a stack on the cursor goes back into the inventory, and no player file knows the cursor
        for (Player p : new Player[]{pa, pb}) if (p != null) p.closeInventory();
        end(s);
        if (pa == null || pb == null) { // can't happen (quit cancels), but never lose items
            if (pa != null) handBack(pa, fromA); else dropAtLastKnown(s.a, fromA);
            if (pb != null) handBack(pb, fromB); else dropAtLastKnown(s.b, fromB);
            return;
        }
        tray(pa, fromA);                                        // what lay on the screens now, whatever was noted before
        tray(pb, fromB);
        boolean saving = Bukkit.getWorlds().get(0).isAutoSave();  // (off: a backup is copying the player files)
        TradeBook.Result r = book == null || !saving ? TradeBook.Result.NO : book.trade(new Port(pa), new Port(pb));
        if (r == TradeBook.Result.NO) {
            for (Player p : List.of(pa, pb)) {
                handOut(p);
                say(p, "trade-not-now");
            }
            plugin.testHooks().log("SMPTRADE", Map.of("event", "failed"));
            return;
        }
        for (Player p : List.of(pa, pb)) if (p.getPersistentDataContainer().has(trayKey)) say(p, "trade-rest");
        for (Player p : List.of(pa, pb)) {
            p.playSound(p.getLocation(), Sound.ENTITY_VILLAGER_YES, 0.6f, 1.2f);
            say(p, "trade-done", "name", p.equals(pa) ? pb.getName() : pa.getName());
        }
        Map<String, Object> l = new LinkedHashMap<>();
        l.put("event", "done");
        l.put("a", pa.getName());
        l.put("b", pb.getName());
        l.put("aGave", fromA.size());
        l.put("bGave", fromB.size());
        last = l;
        plugin.testHooks().log("SMPTRADE", l);
    }

    /**
     * The server stops (or the plugin is disabled) with trades open: each offer goes back to its owner now. A disabling
     * plugin gets no close events and may not schedule anything, so the usual cancel() never ran and both offers were
     * gone after the restart (hard-test phase 2026-12-22: 5 diamonds on a trade screen, a `stop`, an empty inventory).
     */
    void shutdown() {
        for (Session s : new java.util.HashSet<>(sessions.values())) {
            if (!s.flow.settle()) continue;
            sessions.remove(s.a);
            sessions.remove(s.b);
            for (boolean a : new boolean[]{true, false}) {
                List<ItemStack> back = takeOffer(s.side(a));
                UUID u = a ? s.a : s.b;
                Player p = Bukkit.getPlayer(u);
                if (p == null) { dropAtLastKnown(u, back); continue; }
                handBack(p, back);
                p.closeInventory();                                 // the cursor's stack goes back too (vanilla)
                p.saveData();
            }
        }
    }

    private static List<ItemStack> takeOffer(Side sd) {
        List<ItemStack> l = offer(sd);
        if (sd != null) for (int slot : OFFER) sd.inv.setItem(slot, null);
        return l;
    }

    private static List<ItemStack> offer(Side sd) {
        List<ItemStack> l = new ArrayList<>();
        if (sd != null) for (int slot : OFFER) {
            ItemStack it = sd.inv.getItem(slot);
            if (it != null && !it.isEmpty()) l.add(it.clone());
        }
        return l;
    }

    /** Close both screens and forget the session (after the offers were taken out). */
    private void end(Session s) {
        sessions.remove(s.a);
        sessions.remove(s.b);
        for (Side sd : new Side[]{s.sideA, s.sideB})
            if (sd != null) for (var v : new ArrayList<>(sd.inv.getViewers())) Bukkit.getScheduler().runTask(plugin, () -> v.closeInventory());
    }

    /** Into the inventory; returns what didn't fit. */
    private static List<ItemStack> give(Player p, List<ItemStack> items) {
        List<ItemStack> rest = new ArrayList<>();
        for (ItemStack it : items) rest.addAll(p.getInventory().addItem(it.clone()).values());
        return rest;
    }

    private void dropAtLastKnown(UUID u, List<ItemStack> items) {
        var op = Bukkit.getOfflinePlayer(u);
        var loc = op.getLocation();
        if (loc == null || loc.getWorld() == null) { plugin.getLogger().severe("trade: no location to return items for " + u + ": " + items); return; }
        for (ItemStack it : items) loc.getWorld().dropItemNaturally(loc, it);
    }

    private void tick() {
        for (Session s : new java.util.HashSet<>(sessions.values())) {
            TradeFlow.Tick t = s.flow.tick();
            if (t == TradeFlow.Tick.EXECUTE) execute(s);
            else if (t == TradeFlow.Tick.COUNTING && s.flow.ticksLeft() % 20 == 0) refresh(s);
        }
        long now = plugin.clock().millis();
        requests.values().removeIf(r -> now - r.at() > requestMs());
    }

    // ------------------------------------------------------------------ discovery: two players near each other
    private void nearbyHint() {
        if (!plugin.settings().on("trade.enabled")) return;
        List<Player> ps = new ArrayList<>(Bukkit.getOnlinePlayers());
        for (Player a : ps) {
            if (!plugin.settings().play(a.getWorld()) || plugin.hints().seen(a, "trade")
                    || !plugin.hints().seen(a, "friends-how")) continue;      // (friends come first: Nudges)
            for (Player b : ps)
                if (b != a && b.getWorld() == a.getWorld() && b.getLocation().distanceSquared(a.getLocation()) <= 25) {
                    plugin.hints().offer(a, "trade", Placeholder.unparsed("name", b.getName()));
                    break;
                }
        }
    }
}
