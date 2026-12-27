package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.BaseBook;
import fun.cuzzilla.smp.polish.core.BaseBook.Base;
import fun.cuzzilla.smp.polish.core.BaseBook.Journal;
import fun.cuzzilla.smp.polish.core.BaseBook.Kind;
import fun.cuzzilla.smp.polish.core.BaseBook.Owed;
import fun.cuzzilla.smp.polish.core.BaseBook.Rec;
import fun.cuzzilla.smp.polish.core.BaseRaid;
import fun.cuzzilla.smp.polish.core.BaseRules;
import fun.cuzzilla.smp.polish.core.BaseRules.Area;
import fun.cuzzilla.smp.polish.core.BaseRules.Verdict;
import fun.cuzzilla.smp.polish.core.ShopItems.Stack;
import fun.cuzzilla.smp.polish.core.ShopTxn;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.Statistic;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Display;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.persistence.PersistentDataType;

/**
 * Bases (docs/FRIENDS-BASES-PLAN.md § 3-5): one block claims a square of land for its owner and their friends. Inside it
 * only they put up shops and mailboxes, and the owner can send a stranger's back to them. It is no protection: building,
 * breaking and fighting stay vanilla.
 * <p>
 * The block is bedrock wearing a model (an item display), so nothing in the game moves or destroys it; bases.yml says
 * which blocks are bases, and a missing one is put back. The rules are core/BaseRules', the raid's clock core/BaseRaid's,
 * and every change that moves an item goes through core/BaseBook (exactly once, whenever the server dies). The menus are
 * {@link BaseMenu}'s, the border {@link BaseBorder}'s, breaking a block {@link BaseRaids}'.
 * <p>
 * For what comes next (the base alarm, turrets): {@link #baseAt}, {@link #allowed}, and {@link #listen} for a base that
 * starts, changes or ends and for players walking in and out. Nothing here tells a player they walked into someone's base.
 */
final class Bases implements Listener {
    static final NamespacedKey MODEL = new NamespacedKey("smp", "base_block");
    static final Material BLOCK = Material.BEDROCK;
    static final NamespacedKey PSEQ = new NamespacedKey("smp", "base-pseq");
    static final NamespacedKey LEVEL = new NamespacedKey("smp", "base-level");
    static final NamespacedKey LOOK = new NamespacedKey("smp", "base-look");
    static final NamespacedKey RECIPE = new NamespacedKey("smp", "base_block");

    /** What other features hear of a base. Main thread, after the change is on disk. */
    interface Events {
        default void started(UUID owner, Base b) { }
        /** Bigger. */
        default void changed(UUID owner, Base b) { }
        /** Taken down by its owner, or it fell. */
        default void ended(UUID owner, Base b, boolean fell) { }
        /** A player (anyone: the owner, a friend, a stranger) is in this base now, or not any more. */
        default void entered(Player p, UUID owner, Base b) { }
        default void left(Player p, UUID owner, Base b) { }
    }

    /** One size: blocks each way, and what growing to it costs (null for the first). */
    record Level(int radius, Material item, int count) {
        int side() { return 2 * radius + 1; }
    }

    /** A base and whose it is. */
    record Found(UUID owner, Base base) { }

    private final SmpPolish plugin;
    private final File file, playerDir;
    private final BaseBook book;
    /** Places a base block stood at: a chunk saved before a crash can still have it, so they are looked at on load. */
    private final Set<String> gone = new LinkedHashSet<>();
    private final Set<String> written = new java.util.HashSet<>();
    private final Map<UUID, Location> beds = new HashMap<>();
    private final Map<UUID, UUID> inside = new HashMap<>();
    private final Map<UUID, Long> placedAt = new HashMap<>(), roomTold = new HashMap<>();
    private final List<Events> listeners = new ArrayList<>();
    private final Set<String> saveFails = new java.util.HashSet<>();
    private final BaseMenu menu;
    private final BaseBorder border;
    private final BaseRaids raids;
    private boolean broken, diskFails;

    Bases(SmpPolish plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "bases.yml");
        this.playerDir = ShopFiles.playerData(Bukkit.getWorlds().isEmpty() ? plugin.getDataFolder()
                : Shops.levelOf(Bukkit.getWorlds().get(0).getWorldFolder()));
        this.book = new BaseBook(this::write, this::alert);
        load();
        recipe();
        border = new BaseBorder(plugin, this);
        menu = new BaseMenu(plugin, this);
        raids = new BaseRaids(plugin, this);
        for (Listener l : new Listener[]{this, border, menu, raids}) Bukkit.getPluginManager().registerEvents(l, plugin);
        Bukkit.getScheduler().runTaskTimer(plugin, this::verify, 20, 1200);
        Bukkit.getScheduler().runTaskTimer(plugin, this::handOver, 60, 60);
        Bukkit.getScheduler().runTaskTimer(plugin, this::walk, 10, 10);
        Bukkit.getScheduler().runTaskTimer(plugin, this::nearBedHints, 1200, 1200);
        hooks();
    }

    // ------------------------------------------------------------------ for other features

    void listen(Events e) { listeners.add(e); }

    /** The base this block of land belongs to, or null. */
    Found baseAt(Location l) {
        return l.getWorld() == null || !on(l.getWorld()) ? null : baseAt(l.getWorld().getName(), l.getBlockX(), l.getBlockZ());
    }

    Found baseAt(String world, int x, int z) {
        for (var e : book.all().entrySet()) {
            Base b = e.getValue().base();
            if (b != null && area(b).contains(world, x, z)) return new Found(e.getKey(), b);
        }
        return null;
    }

    /** May this player put up a shop, a mailbox, a turret or an alarm here? Everywhere outside bases; inside only the
     *  owner and their friends. */
    boolean allowed(UUID who, Location at) {
        Found f = baseAt(at);
        return f == null || ours(who, f.owner());
    }

    /** The owner themselves or a friend of theirs. */
    boolean ours(UUID who, UUID owner) {
        return who.equals(owner) || plugin.friends() != null && plugin.friends().areFriends(who, owner);
    }

    /** {@link #allowed}, with the line that says why not. */
    boolean mayPlace(Player p, Location at) {
        if (allowed(p.getUniqueId(), at)) return true;
        bar(p, "base-not-yours");
        plugin.hints().offerChat(p, "base-refused", "hint-base-refused");
        log("refused-inside", p, Map.of());
        return false;
    }

    Base baseOf(UUID owner) { return book.get(owner).base(); }

    /** The base whose block this is. */
    Found blockOf(Block b) {
        if (b == null || b.getType() != BLOCK) return null;
        String w = b.getWorld().getName();
        for (var e : book.all().entrySet()) {
            Base x = e.getValue().base();
            if (x != null && x.x() == b.getX() && x.y() == b.getY() && x.z() == b.getZ() && x.world().equals(w)) return new Found(e.getKey(), x);
        }
        return null;
    }

    boolean isBase(Block b) { return blockOf(b) != null; }

    // ------------------------------------------------------------------ settings

    boolean on(World w) {
        return !broken && plugin.settings().on("bases.enabled") && plugin.settings().play(w) && !plugin.sideServer()
                && (plugin.museum() == null || !plugin.museum().here(w));
    }

    private boolean enabled() { return plugin.settings().on("bases.enabled") && !plugin.sideServer(); }

    int cfg(String k, int def) { return plugin.settings().merged().getInt("bases." + k, def); }

    List<Level> levels() {
        List<Level> l = new ArrayList<>();
        for (Map<?, ?> m : plugin.settings().merged().getMapList("bases.levels")) {
            Object item = m.get("item");
            l.add(new Level(((Number) m.get("radius")).intValue(), item == null ? null : Material.matchMaterial(String.valueOf(item)),
                    m.get("count") instanceof Number n ? n.intValue() : 0));
        }
        return l;
    }

    Level level(int i) {
        List<Level> l = levels();
        return l.get(Math.max(0, Math.min(l.size() - 1, i)));
    }

    /** The next size, or null at the biggest. */
    Level next(Base b) { return b.level() + 1 < levels().size() ? level(b.level() + 1) : null; }

    Area area(Base b) { return new Area(b.world(), b.x(), b.z(), level(b.level()).radius()); }

    /** The whole square stays this far from spawn (the small test plot has its own number). */
    int spawnDistance(World w) { return plugin.settings().testPlot(w) ? cfg("spawn-distance-plot", 40) : cfg("spawn-distance", 150); }

    long now() { return plugin.clock().millis(); }
    BaseBook book() { return book; }
    BaseBorder border() { return border; }
    BaseRaids raids() { return raids; }

    // ------------------------------------------------------------------ the item
    ItemStack item(int level) {
        Level l = level(level);
        ItemStack s = new ItemStack(BLOCK);
        s.editMeta(m -> {
            m.displayName(line("Base Block", Brand.GLOW));
            m.lore(List.of(
                    line(l.side() + " × " + l.side() + " blocks around it, bottom to top", Brand.TEXT),
                    line("inside only you + friends open shops and put up mailboxes", Brand.IRON),
                    line("one per player · hold it to see the border · /help base", Brand.IRON)));
            m.setItemModel(MODEL);
            m.setMaxStackSize(1);
            m.getPersistentDataContainer().set(LEVEL, PersistentDataType.INTEGER, level);
        });
        return s;
    }

    private static Component line(String s, net.kyori.adventure.text.format.TextColor c) {
        return Component.text(s, c).decoration(TextDecoration.ITALIC, false);
    }

    boolean isBaseItem(ItemStack s) { return s != null && s.getType() == BLOCK && levelOf(s) >= 0; }

    /** The size a base block has kept; -1 = no base block. */
    int levelOf(ItemStack s) {
        if (s == null || s.isEmpty() || !s.hasItemMeta()) return -1;
        Integer l = s.getItemMeta().getPersistentDataContainer().get(LEVEL, PersistentDataType.INTEGER);
        return l == null ? -1 : Math.max(0, Math.min(levels().size() - 1, l));
    }

    private void recipe() {
        Bukkit.removeRecipe(RECIPE);
        if (!enabled() || plugin.settings().qolWorlds().isEmpty()) return;
        ShapedRecipe r = new ShapedRecipe(RECIPE, item(0));
        r.shape("IOI", "OPO", "IOI");
        r.setIngredient('I', Material.IRON_BLOCK);
        r.setIngredient('O', Material.OBSIDIAN);
        r.setIngredient('P', Material.ENDER_PEARL);
        Bukkit.addRecipe(r);
    }

    // ------------------------------------------------------------------ the player side of a change
    /** A live player as core/BaseBook sees them. */
    private final class Port implements ShopTxn.PlayerPort {
        final Player p;
        Port(Player p) { this.p = p; }
        @Override public UUID id() { return p.getUniqueId(); }
        @Override public String name() { return p.getName(); }
        @Override public Stack[] storage() {
            ItemStack[] c = p.getInventory().getStorageContents();
            Stack[] out = new Stack[36];
            for (int i = 0; i < 36 && i < c.length; i++) out[i] = ShopFiles.stack(c[i]);
            return out;
        }
        @Override public int heldSlot() { return p.getInventory().getHeldItemSlot(); }
        @Override public void set(int slot, Stack s) {
            p.getInventory().setItem(slot, s == null ? null : ShopFiles.item(s));
            if (s != null && plugin.combat() != null) plugin.combat().rescan(p);
        }
        @Override public long pseq() {
            Long v = p.getPersistentDataContainer().get(PSEQ, PersistentDataType.LONG);
            return v == null ? 0 : v;
        }
        @Override public void setPseq(long v) { p.getPersistentDataContainer().set(PSEQ, PersistentDataType.LONG, v); }
        @Override public void save() {
            if (saveFails.contains(p.getName())) return;                // (test hook)
            p.saveData();
        }
        @Override public long savedPseq() { return ShopFiles.savedPseq(playerDir, p.getUniqueId(), PSEQ.toString()); }
    }

    /**
     * Nothing may change right now: a backup is copying the files (the world isn't saving), or this player's last change
     * never reached their file. Tries to settle the second.
     */
    boolean busy(Player p) {
        if (!Bukkit.getWorlds().get(0).isAutoSave()) return true;
        return p != null && !book.settle(new Port(p));
    }

    private BaseBook.Result commit(Player p, Stack[] after, java.util.function.UnaryOperator<Rec> to, String op) {
        BaseBook.Result r = book.commit(new Port(p), after, to, op);
        log(op, p, Map.of("result", r.name()));
        return r;
    }

    // ------------------------------------------------------------------ putting one up
    /** Why this player can't have a base of this size here: a message key, or null when they can. */
    String refusal(Player p, World w, int x, int z, int level) {
        if (!on(w)) return "base-world";
        Rec r = book.get(p.getUniqueId());
        if (r.base() != null) return "base-have";
        if (r.noBaseUntil() > now()) return "base-wait";
        return fits(p.getUniqueId(), w, new Area(w.getName(), x, z, level(level).radius()));
    }

    /** The land itself: null when a base of this owner with this area may be here. */
    private String fits(UUID owner, World w, Area a) {
        List<BaseRules.Other> others = new ArrayList<>();
        book.all().forEach((u, r) -> { if (r.base() != null) others.add(new BaseRules.Other(u, area(r.base()))); });
        Location spawn = w.getSpawnLocation();
        Verdict v = BaseRules.check(owner, a, spawn.getBlockX(), spawn.getBlockZ(), spawnDistance(w), cfg("bed-distance", 48), others,
                allBeds(), (x, y) -> plugin.friends() != null && plugin.friends().areFriends(x, y));
        return switch (v) {
            case OK -> null;
            case SPAWN -> "base-spawn";
            case FRIENDS_BASE -> "base-friend-overlap";
            case OTHER_BASE -> "base-overlap";
            case BED -> "base-bed";
        };
    }

    /** What the refusal lines say about numbers. */
    TagResolver[] values(Player p) {
        Base b = baseOf(p.getUniqueId());
        long wait = Math.max(0, book.get(p.getUniqueId()).noBaseUntil() - now());
        return new TagResolver[]{ph("spawn", spawnDistance(p.getWorld())), ph("time", Friends.hours(wait)),
                ph("x", b == null ? 0 : b.x()), ph("y", b == null ? 0 : b.y()), ph("z", b == null ? 0 : b.z())};
    }

    static TagResolver ph(String k, Object v) { return Placeholder.unparsed(k, String.valueOf(v)); }

    void bar(Player p, String key, TagResolver... v) { plugin.messenger().send(p, key, Messenger.Channel.ACTIONBAR, v); }
    void chat(Player p, String key, TagResolver... v) { plugin.messenger().send(p, key, Messenger.Channel.CHAT, v); }

    /** The event only says where: it is always refused, and the block is put up a tick later with the item taken in the
     *  same step (the event's own undo puts the hand back as it was). */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onPlace(BlockPlaceEvent e) {
        if (!isBaseItem(e.getItemInHand())) return;
        e.setCancelled(true);
        Player p = e.getPlayer();
        if (e.getHand() != EquipmentSlot.HAND) { bar(p, "base-main-hand"); return; }
        Block b = e.getBlockPlaced();
        Bukkit.getScheduler().runTask(plugin, () -> place(p, b));
    }

    private void place(Player p, Block b) {
        ItemStack held = p.getInventory().getItemInMainHand();
        if (!p.isOnline() || p.isDead() || !isBaseItem(held) || !b.isReplaceable()) return;
        int level = levelOf(held);
        String no = refusal(p, b.getWorld(), b.getX(), b.getZ(), level);
        if (no == null && busy(p)) no = "base-busy";
        if (no != null) {
            bar(p, no, values(p));
            p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, SoundCategory.PLAYERS, 0.5f, 0.6f);
            log("refused", p, Map.of("why", no));
            return;
        }
        Port port = new Port(p);
        Stack[] slots = port.storage();
        // (creative keeps its item, like any block)
        Stack[] after = p.getGameMode() == GameMode.CREATIVE ? slots : BaseBook.without(slots, ShopFiles.stack(held.asOne()), 1, port.heldSlot());
        Base base = new Base(b.getWorld().getName(), b.getX(), b.getY(), b.getZ(), level, now());
        if (after == null || commit(p, after, r -> r.withName(p.getName()).withBase(base).withNoBaseUntil(0), "place") != BaseBook.Result.OK) {
            bar(p, "base-failed");
            return;
        }
        stand(base);
        placedAt.put(p.getUniqueId(), now());
        b.getWorld().playSound(b.getLocation().add(0.5, 0.5, 0.5), Sound.BLOCK_BEACON_ACTIVATE, SoundCategory.BLOCKS, 0.8f, 1.2f);
        border.show(p, area(base), false, 20);
        chat(p, "base-placed", ph("side", level(level).side()));
        plugin.hints().offerChat(p, "base-placed", "hint-base-placed");
        for (Events l : listeners) l.started(p.getUniqueId(), base);
    }

    // ------------------------------------------------------------------ bigger / down
    /** Why it can't grow right now, or null. */
    String upgradeRefusal(Player p, Base b) {
        Level n = next(b);
        World w = Bukkit.getWorld(b.world());
        if (n == null) return "base-biggest";
        if (w == null || !on(w)) return "base-world";
        return fits(p.getUniqueId(), w, new Area(b.world(), b.x(), b.z(), n.radius()));
    }

    /** Checked first, then paid: a refusal takes nothing. */
    boolean upgrade(Player p, int from) {
        Base b = baseOf(p.getUniqueId());
        if (b == null || b.level() != from) return false;               // (the dialog was about another size)
        String no = upgradeRefusal(p, b);
        if (no == null && busy(p)) no = "base-busy";
        Level n = next(b);
        Port port = new Port(p);
        Stack[] slots = port.storage(), after = slots;
        if (no == null && p.getGameMode() != GameMode.CREATIVE) {
            after = BaseBook.without(slots, ShopFiles.stack(new ItemStack(n.item())), n.count(), port.heldSlot());
            if (after == null) no = "base-price";
        }
        if (no != null) {
            bar(p, no, with(values(p), ph("cost", n == null ? "" : cost(n))));
            log("refused", p, Map.of("why", no));
            return false;
        }
        if (commit(p, after, r -> r.withBase(r.base().withLevel(from + 1)), "upgrade") != BaseBook.Result.OK) {
            bar(p, "base-failed");
            return false;
        }
        Base big = baseOf(p.getUniqueId());
        p.playSound(p.getLocation(), Sound.BLOCK_BEACON_POWER_SELECT, SoundCategory.PLAYERS, 0.7f, 1.2f);
        border.show(p, area(big), false, 20);
        chat(p, "base-bigger", ph("side", n.side()));
        for (Events l : listeners) l.changed(p.getUniqueId(), big);
        return true;
    }

    private static TagResolver[] with(TagResolver[] a, TagResolver b) {
        TagResolver[] r = java.util.Arrays.copyOf(a, a.length + 1);
        r[a.length] = b;
        return r;
    }

    static String cost(Level l) { return l.count() + "× " + name(l.item()); }

    static String name(Material m) {
        String s = m.getKey().getKey().replace('_', ' ');
        return s;
    }

    /** The owner takes it down: the block goes into their inventory with its size. Not while someone is breaking it. */
    boolean takeDown(Player p) {
        Base b = baseOf(p.getUniqueId());
        if (b == null) return false;
        String no = raids.running(p.getUniqueId()) ? "base-down-raid" : busy(p) ? "base-busy" : null;
        Stack[] after = no != null ? null : BaseBook.with(new Port(p).storage(), ShopFiles.stack(item(b.level())));
        if (no == null && after == null) no = "base-down-room";
        if (no != null) { bar(p, no); return false; }
        if (commit(p, after, r -> r.withBase(null), "down") != BaseBook.Result.OK) { bar(p, "base-failed"); return false; }
        clear(b);
        bar(p, "base-down");
        p.playSound(p.getLocation(), Sound.BLOCK_BEACON_DEACTIVATE, SoundCategory.PLAYERS, 0.7f, 1.2f);
        for (Events l : listeners) l.ended(p.getUniqueId(), b, false);
        return true;
    }

    /** The raid is through: the block is on its way back to its owner, and they can't put one up for a while. False: it
     *  couldn't be written (nothing happened, try again). */
    boolean fall(UUID owner) {
        Rec r = book.get(owner);
        Base b = r.base();
        if (b == null || busy(null)) return false;
        String id = UUID.randomUUID().toString();
        long until = now() + cfg("lock-minutes", 60) * 60_000L;
        boolean online = Bukkit.getPlayer(owner) != null;
        if (!book.change(owner, x -> {
            Rec n = x.withBase(null).plus(new Owed(id, Kind.BASE, b.level(), null, true)).withNoBaseUntil(until);
            return online ? n : n.tell("base-news-fell");
        })) return false;
        clear(b);
        for (Events l : listeners) l.ended(owner, b, true);
        return true;                                                     // (handOver, within 3 s: after the line that it fell)
    }

    // ------------------------------------------------------------------ things on their way back
    /** Whatever is owed: a base block by mail (or into the hands of an owner without a mailbox), a sent-back mailbox into
     *  the hands of its owner. */
    private void handOver() {
        if (busy(null)) return;
        for (UUID u : List.copyOf(book.all().keySet())) {
            for (Owed o : List.copyOf(book.get(u).owed())) {
                if (!o.ready() || book.held(u)) continue;
                ItemStack it = o.kind() == Kind.BASE ? item(o.level()) : plugin.mailboxes().item();
                String letter = o.kind() == Kind.BASE ? "Your base fell. Here is its block, as big as it was." : "Your mailbox came back.";
                // the mail remembers which of these it has taken in, in the same write: a crash between the two files
                // can't send one twice
                if (plugin.mailboxes().deliver(u, "smp.cuzzilla.fun", letter, List.of(it), o.id())) {
                    crash("mailed");
                    if (book.change(u, r -> r.minus(o.id()))) plugin.mailboxes().forgetReceipt(o.id());
                    log("mailed", null, Map.of("kind", o.kind().name(), "to", book.get(u).name()));
                    continue;
                }
                Player p = Bukkit.getPlayer(u);
                if (p == null || p.isDead() || !plugin.settings().play(p.getWorld()) || p.getGameMode() == GameMode.SPECTATOR || busy(p)) continue;
                Stack[] after = BaseBook.with(new Port(p).storage(), ShopFiles.stack(it));
                String what = o.kind() == Kind.BASE ? "base block" : "mailbox";
                if (after == null) {
                    Long told = roomTold.get(u);
                    if (told == null || now() - told > 300_000) {
                        roomTold.put(u, now());
                        chat(p, "base-back-room", ph("what", what));
                    }
                } else if (commit(p, after, r -> r.minus(o.id()), "hand-over") == BaseBook.Result.OK) {
                    roomTold.remove(u);
                    chat(p, "base-back", ph("what", what));
                }
            }
        }
    }

    /**
     * A stranger's mailbox in this base goes back to its owner. What is owed is written first, not yet ready; then the
     * mailbox goes; then it is ready. After a crash in between, whether the mailbox still stands decides.
     */
    boolean sendMailboxBack(Player by, String key) {
        var box = plugin.mailboxes().list().stream().filter(b -> b.key().equals(key)).findFirst().orElse(null);
        World w = box == null ? null : Bukkit.getWorld(box.world());
        if (w == null || !mine(by, w, box.x(), box.z()) || ours(box.owner(), by.getUniqueId())) return false;
        if (busy(by) || book.held(box.owner())) { bar(by, "base-busy"); return false; }
        w.getChunkAt(box.x() >> 4, box.z() >> 4);                        // (inside this base: next to always loaded)
        UUID to = box.owner();
        String id = UUID.randomUUID().toString();
        boolean online = Bukkit.getPlayer(to) != null;
        if (!book.change(to, r -> r.withName(box.ownerName()).plus(new Owed(id, Kind.MAILBOX, 0, key, false)))) { bar(by, "base-failed"); return false; }
        crash("owed");
        if (!plugin.mailboxes().sendBack(key)) {
            book.change(to, r -> r.minus(id));
            bar(by, "base-failed");
            return false;
        }
        crash("removed");
        // (a write that fails here is made good at the next start, like a crash)
        book.change(to, r -> {
            Rec n = r.withOwed(r.owed().stream().map(o -> o.id().equals(id) ? o.confirmed() : o).toList());
            return n.tell("base-news-mailbox");
        });
        crash("confirmed");
        if (online) {                                                    // (said first, then written down that it was)
            chat(Bukkit.getPlayer(to), "base-news-mailbox");
            book.change(to, r -> r.withNews(r.news().stream().filter(k -> !k.equals("base-news-mailbox")).toList()));
        }
        log("mailbox-back", by, Map.of("to", box.ownerName()));
        handOver();
        return true;
    }

    /** A stranger's shop in this base goes back: everything in it waits in its owner's "My shops". */
    boolean sendShopBack(Player by, String shop) {
        ShopView v = plugin.shops().view(shop);
        World w = v == null || v.lost() ? null : Bukkit.getWorld(v.world());
        if (w == null || !mine(by, w, v.x(), v.z()) || ours(v.owner(), by.getUniqueId())) return false;
        if (busy(by) || !plugin.shopsCore().evict(shop, by.getUniqueId())) { bar(by, "base-busy"); return false; }
        log("shop-back", by, Map.of("shop", shop, "to", v.ownerName()));
        return true;
    }

    /** This land is in this player's own base, and not at spawn (where nothing can ever be sent back). */
    private boolean mine(Player p, World w, int x, int z) {
        Base b = baseOf(p.getUniqueId());
        Location s = w.getSpawnLocation();
        return b != null && area(b).contains(w.getName(), x, z)
                && Math.hypot(x - s.getBlockX(), z - s.getBlockZ()) >= spawnDistance(w);
    }

    /** Everything of people who aren't friends of the owner, standing in their base, also from before it was one. */
    record Strange(String id, boolean shop, String what, String owner, int x, int y, int z) { }

    List<Strange> strangers(Player p) {
        List<Strange> l = new ArrayList<>();
        Base b = baseOf(p.getUniqueId());
        World w = b == null ? null : Bukkit.getWorld(b.world());
        if (w == null) return l;
        for (ShopView v : plugin.shops().all())
            if (!v.lost() && v.world().equals(b.world()) && mine(p, w, v.x(), v.z()) && !ours(v.owner(), p.getUniqueId()))
                l.add(new Strange(v.id(), true, v.sellTemplate() == null ? "showcase" : ShopDisplays.name(v.sellTemplate()), v.ownerName(), v.x(), v.y(), v.z()));
        for (var m : plugin.mailboxes().list())
            if (m.world().equals(b.world()) && mine(p, w, m.x(), m.z()) && !ours(m.owner(), p.getUniqueId()))
                l.add(new Strange(m.key(), false, "mailbox", m.ownerName(), m.x(), m.y(), m.z()));
        return l;
    }

    // ------------------------------------------------------------------ the block in the world
    private void stand(Base b) {
        World w = Bukkit.getWorld(b.world());
        if (w == null || !w.isChunkLoaded(b.x() >> 4, b.z() >> 4)) return;
        Block bl = w.getBlockAt(b.x(), b.y(), b.z());
        if (bl.getType() != BLOCK) bl.setType(BLOCK, false);
        if (look(w, b.x(), b.y(), b.z()) != null) return;
        ItemStack model = new ItemStack(BLOCK);
        model.editMeta(m -> {
            m.setItemModel(MODEL);
            m.displayName(Component.text("Base Block"));               // (the client's look-at panel names the block by it)
        });
        w.spawn(new Location(w, b.x() + 0.5, b.y() + 0.5, b.z() + 0.5), ItemDisplay.class, d -> {
            d.setItemStack(model);
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            d.setTransformation(new org.bukkit.util.Transformation(new org.joml.Vector3f(), new org.joml.AxisAngle4f(),
                    new org.joml.Vector3f(1.004f, 1.004f, 1.004f), new org.joml.AxisAngle4f()));
            d.setBrightness(new Display.Brightness(15, 15));            // (inside a solid block it's dark)
            d.setPersistent(false);                                     // (put there again with its chunk)
            d.getPersistentDataContainer().set(LOOK, PersistentDataType.STRING, b.key());
        });
    }

    private static ItemDisplay look(World w, int x, int y, int z) {
        for (ItemDisplay d : w.getNearbyEntitiesByType(ItemDisplay.class, new Location(w, x + 0.5, y + 0.5, z + 0.5), 0.3))
            if (d.getPersistentDataContainer().has(LOOK)) return d;
        return null;
    }

    /** No base here any more: its block goes, now or when its chunk loads. */
    private void clear(Base b) { clear(b.world(), b.x(), b.y(), b.z()); }

    private void clear(String world, int x, int y, int z) {
        World w = Bukkit.getWorld(world);
        if (w == null || !w.isChunkLoaded(x >> 4, z >> 4)) return;
        for (Rec r : book.all().values())
            if (r.base() != null && r.base().key().equals(world + ":" + x + ":" + y + ":" + z)) return;
        ItemDisplay d = look(w, x, y, z);
        if (d != null) d.remove();
        Block b = w.getBlockAt(x, y, z);
        if (b.getType() == BLOCK) b.setType(Material.AIR, false);
    }

    private boolean looked;

    private void verify() {
        if (!looked) {                                                   // chunks that were loaded before this plugin was
            looked = true;
            for (String k : gone) {
                String[] p = k.split(":");
                clear(p[0], Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3]));
            }
        }
        for (Rec r : book.all().values()) if (r.base() != null) stand(r.base());
        book.flush();
    }

    @EventHandler
    void onChunk(ChunkLoadEvent e) {
        String w = e.getWorld().getName();
        int cx = e.getChunk().getX(), cz = e.getChunk().getZ();
        for (Rec r : book.all().values()) {
            Base b = r.base();
            if (b != null && b.world().equals(w) && b.x() >> 4 == cx && b.z() >> 4 == cz) Bukkit.getScheduler().runTask(plugin, () -> {
                for (Rec x : book.all().values()) if (b.equals(x.base())) stand(b);
            });
        }
        for (String k : gone) {
            String[] p = k.split(":");
            int x = Integer.parseInt(p[1]), y = Integer.parseInt(p[2]), z = Integer.parseInt(p[3]);
            if (p[0].equals(w) && x >> 4 == cx && z >> 4 == cz) Bukkit.getScheduler().runTask(plugin, () -> clear(w, x, y, z));
        }
    }

    /** Bedrock breaks for nobody but a player in creative: not this one either (its owner takes it down in its menu). */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    void onBreak(BlockBreakEvent e) {
        Found f = blockOf(e.getBlock());
        if (f == null) return;
        e.setCancelled(true);
        bar(e.getPlayer(), ours(e.getPlayer().getUniqueId(), f.owner()) ? "base-use-menu" : "base-creative");
    }

    @EventHandler(priority = EventPriority.HIGH)
    void onUse(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        Found f = blockOf(e.getClickedBlock());
        if (f == null) return;
        Player p = e.getPlayer();
        if (p.isSneaking() && e.getItem() != null && e.getItem().getType().isBlock()) return;    // building against it
        e.setCancelled(true);
        if (e.getHand() != EquipmentSlot.HAND) return;
        Long placed = placedAt.get(p.getUniqueId());                     // (the click that put it up repeats while held)
        if (placed != null && now() - placed < 1500) return;
        if (!on(p.getWorld())) { bar(p, "base-world"); return; }
        menu.open(p, f, e.getItem());
    }

    // ------------------------------------------------------------------ beds
    /** Where everyone sleeps: online players as it is now, the others from the last time they were seen. */
    private List<BaseRules.Bed> allBeds() {
        if (beds.isEmpty()) for (OfflinePlayer o : Bukkit.getOfflinePlayers()) if (!o.isOnline()) beds.put(o.getUniqueId(), o.getRespawnLocation(false));
        for (Player p : Bukkit.getOnlinePlayers()) beds.put(p.getUniqueId(), p.getRespawnLocation(false));
        List<BaseRules.Bed> l = new ArrayList<>();
        beds.forEach((u, at) -> {
            if (at != null && at.getWorld() != null) l.add(new BaseRules.Bed(u, at.getWorld().getName(), at.getBlockX(), at.getBlockZ()));
        });
        return l;
    }

    /** After half an hour of play, next to their own bed: a base is a thing. Once. */
    private void nearBedHints() {
        for (Player p : Bukkit.getOnlinePlayers()) hintNearBed(p);
    }

    private void hintNearBed(Player p) {
        if (!enabled() || !on(p.getWorld()) || baseOf(p.getUniqueId()) != null || plugin.hints().seen(p, "base")) return;
        if (p.getStatistic(Statistic.PLAY_ONE_MINUTE) / 1200 < cfg("hint-after-minutes", 30)) return;
        Location bed = p.getRespawnLocation(false);
        if (bed == null || !p.getWorld().equals(bed.getWorld()) || bed.distanceSquared(p.getLocation()) > 48 * 48) return;
        plugin.hints().offer(p, "base");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onCraft(CraftItemEvent e) {
        if (isBaseItem(e.getRecipe().getResult()) && e.getWhoClicked() instanceof Player p) plugin.hints().offerAfterScreen(p, "base-crafted");
    }

    // ------------------------------------------------------------------ coming, going, walking in and out
    @EventHandler
    void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        UUID u = p.getUniqueId();
        if (enabled()) p.discoverRecipe(RECIPE);
        book.settle(new Port(p));
        Rec r = book.get(u);
        if (r != Rec.NONE && !r.name().equals(p.getName())) book.change(u, x -> x.withName(p.getName()));
        if (r.news().isEmpty()) return;
        Bukkit.getScheduler().runTaskLater(plugin, () -> {               // after the welcome, the mail and the shops
            if (!p.isOnline()) return;
            List<String> news = new ArrayList<>(new LinkedHashSet<>(book.get(u).news()));
            if (news.isEmpty() || book.held(u)) return;
            // said first, then written down that it was: a crash in between says it twice, it is never lost
            for (String k : news) chat(p, k);
            crash("heard");
            book.change(u, x -> x.withNews(List.of()));
        }, 120);
    }

    @EventHandler
    void onQuit(PlayerQuitEvent e) {
        Player p = e.getPlayer();
        beds.put(p.getUniqueId(), p.getRespawnLocation(false));
        placedAt.remove(p.getUniqueId());
        step(p, null);
    }

    private void walk() {
        for (Player p : Bukkit.getOnlinePlayers()) step(p, baseAt(p.getLocation()));
    }

    private void step(Player p, Found now) {
        UUID was = inside.get(p.getUniqueId());
        if (now == null ? was == null : now.owner().equals(was)) return;
        if (now == null) inside.remove(p.getUniqueId());
        else inside.put(p.getUniqueId(), now.owner());
        Base old = was == null ? null : baseOf(was);
        log("walk", p, Map.of("from", was == null ? "" : was.toString(), "to", now == null ? "" : now.owner().toString()));
        for (Events l : listeners) {
            if (was != null) l.left(p, was, old);
            if (now != null) l.entered(p, now.owner(), now.base());
        }
    }

    // ------------------------------------------------------------------ bases.yml
    private void alert(String text) {
        plugin.getLogger().severe(text);
        plugin.relay().admin(text);
        log("alert", null, Map.of("text", text));
    }

    private void load() {
        SafeYaml.Loaded l = SafeYaml.load(file, plugin.getLogger());
        Map<UUID, Rec> recs = new LinkedHashMap<>();
        if (!l.broken()) {
            try {
                fromYaml(l.yaml(), recs, gone);
            } catch (RuntimeException e) {
                broken = true;
                plugin.getLogger().log(java.util.logging.Level.SEVERE, "bases.yml", e);
            }
        } else broken = true;
        if (broken) {                                                    // (never written over: Bases.write refuses)
            plugin.relay().admin("bases are OFF: bases.yml can't be read");
            return;
        }
        recs.values().forEach(r -> {
            if (r.base() != null) written.add(r.base().key());
            // (a change that was open when the server died: the place it left is empty once it is settled)
            if (r.journal() != null && r.journal().before().base() != null) written.add(r.journal().before().base().key());
        });
        int[] n = book.load(recs, u -> ShopFiles.savedPseq(playerDir, u, PSEQ.toString()));
        // a mailbox that was being sent back when the server died: gone = it's owed, still there = it isn't
        for (var e : Map.copyOf(book.all()).entrySet())
            for (Owed o : e.getValue().owed())
                if (!o.ready()) {
                    boolean stands = plugin.mailboxes().list().stream().anyMatch(b -> b.key().equals(o.box()) && b.owner().equals(e.getKey()));
                    book.change(e.getKey(), stands ? r -> r.minus(o.id())
                            : r -> r.withOwed(r.owed().stream().map(x -> x.id().equals(o.id()) ? x.confirmed() : x).toList()).tell("base-news-mailbox"));
                }
        plugin.testHooks().log("SMPBASE", Map.of("event", "loaded", "kept", n[0], "undone", n[1], "held", n[2]));
    }

    private void write(Map<UUID, Rec> all) throws IOException {
        if (broken) throw new IOException("bases.yml is broken");
        if (diskFails) throw new IOException("test: disk full");
        Set<String> now = new java.util.HashSet<>();
        for (Rec r : all.values()) {
            if (r.base() != null) now.add(r.base().key());
            if (r.journal() != null && r.journal().before().base() != null) now.add(r.journal().before().base().key());
        }
        Set<String> g = new LinkedHashSet<>(gone);
        for (String k : written) if (!now.contains(k)) g.add(k);
        g.removeAll(now);
        SafeYaml.save(toYaml(all, g), file);
        gone.clear();
        gone.addAll(g);
        written.clear();
        written.addAll(now);
    }

    static YamlConfiguration toYaml(Map<UUID, Rec> all, java.util.Collection<String> gone) {
        YamlConfiguration y = new YamlConfiguration();
        all.forEach((u, r) -> {
            put(y.createSection("players." + u), r);
            if (r.journal() != null) {
                ConfigurationSection j = y.createSection("players." + u + ".journal");
                j.set("pseq", r.journal().pseq());
                j.set("op", r.journal().op());
                put(j.createSection("before"), r.journal().before());
            }
        });
        y.set("gone", List.copyOf(gone));
        return y;
    }

    private static void put(ConfigurationSection c, Rec r) {
        c.set("name", r.name());
        if (r.base() != null) {
            Base b = r.base();
            ConfigurationSection s = c.createSection("base");
            s.set("world", b.world());
            s.set("x", b.x());
            s.set("y", b.y());
            s.set("z", b.z());
            s.set("level", b.level());
            s.set("since", b.since());
        }
        List<Map<String, Object>> l = new ArrayList<>();
        for (Owed o : r.owed()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", o.id());
            m.put("kind", o.kind().name());
            m.put("level", o.level());
            m.put("box", o.box() == null ? "" : o.box());
            m.put("ready", o.ready());
            l.add(m);
        }
        if (!l.isEmpty()) c.set("owed", l);
        if (r.noBaseUntil() != 0) c.set("no-base-until", r.noBaseUntil());
        if (!r.news().isEmpty()) c.set("news", r.news());
    }

    static void fromYaml(YamlConfiguration y, Map<UUID, Rec> recs, Set<String> gone) {
        gone.addAll(y.getStringList("gone"));
        ConfigurationSection s = y.getConfigurationSection("players");
        if (s != null) for (String k : s.getKeys(false)) {
            ConfigurationSection c = s.getConfigurationSection(k), j = c.getConfigurationSection("journal");
            Rec r = rec(c);
            if (j != null) r = new Rec(r.name(), r.base(), r.owed(), r.noBaseUntil(), r.news(),
                    new Journal(j.getLong("pseq"), rec(j.getConfigurationSection("before")), j.getString("op", "")));
            recs.put(UUID.fromString(k), r);
        }
    }

    private static Rec rec(ConfigurationSection c) {
        ConfigurationSection b = c.getConfigurationSection("base");
        List<Owed> owed = new ArrayList<>();
        for (Map<?, ?> m : c.getMapList("owed")) {
            String box = String.valueOf(m.get("box"));
            owed.add(new Owed(String.valueOf(m.get("id")), Kind.valueOf(String.valueOf(m.get("kind"))), ((Number) m.get("level")).intValue(),
                    box.isEmpty() ? null : box, Boolean.TRUE.equals(m.get("ready"))));
        }
        return new Rec(c.getString("name", ""), b == null ? null : new Base(java.util.Objects.requireNonNull(b.getString("world")),
                b.getInt("x"), b.getInt("y"), b.getInt("z"), b.getInt("level"), b.getLong("since")),
                owed, c.getLong("no-base-until"), c.getStringList("news"), null);
    }

    void shutdown() {
        border.shutdown();
        raids.shutdown();
        book.flush();
        for (Rec r : book.all().values()) {
            World w = r.base() == null ? null : Bukkit.getWorld(r.base().world());
            if (w == null || !w.isChunkLoaded(r.base().x() >> 4, r.base().z() >> 4)) continue;
            ItemDisplay d = look(w, r.base().x(), r.base().y(), r.base().z());
            if (d != null) d.remove();
        }
    }

    // ------------------------------------------------------------------ test hooks
    void log(String event, Player p, Map<String, Object> extra) {
        if (!plugin.testHooks().active()) return;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("event", event);
        if (p != null) m.put("player", p.getName());
        m.putAll(extra);
        plugin.testHooks().log("SMPBASE", m);
    }

    private String crashAt;

    /** Test hook: the server is killed while it sleeps here. */
    private void crash(String at) {
        if (!at.equals(crashAt)) return;
        crashAt = null;
        sleepForKill(at);
    }

    private void sleepForKill(String at) {
        log("crash-point", null, Map.of("at", at));
        try {
            Thread.sleep(20_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void hooks() {
        TestHooks t = plugin.testHooks();
        t.state("bases", a -> {
            Map<String, Object> all = new LinkedHashMap<>();
            book.all().forEach((u, r) -> {
                Map<String, Object> m = new LinkedHashMap<>();
                Base b = r.base();
                m.put("base", b == null ? null : Map.of("world", b.world(), "x", b.x(), "y", b.y(), "z", b.z(), "level", b.level(),
                        "radius", level(b.level()).radius()));
                m.put("owed", r.owed().stream().map(o -> Map.of("kind", o.kind().name(), "level", o.level(), "ready", o.ready())).toList());
                m.put("wait", Math.max(0, r.noBaseUntil() - now()));
                m.put("news", r.news());
                m.put("held", book.held(u));
                m.put("raid", raids.state(u));
                all.put(r.name(), m);
            });
            return all;
        });
        t.state("base-item", a -> {                                     // `state base-item <player> <level>`
            String[] v = a.trim().split("\\s+");
            Bukkit.getPlayerExact(v[0]).getInventory().addItem(item(Integer.parseInt(v[1])));
            return Map.of("ok", true);
        });
        t.state("base-crash", a -> {                                    // the next change stops at this point (kill -9 there)
            String at = a.trim();
            for (BaseBook.Point p : BaseBook.Point.values()) if (p.name().equals(at)) {
                book.crashAt(p, () -> sleepForKill(at));
                return Map.of("at", at);
            }
            crashAt = at;
            return Map.of("at", at);
        });
        t.state("base-savefail", a -> {                                 // `<player> on|off`: their saves don't land
            String[] v = a.trim().split("\\s+");
            if (v[1].equals("on")) saveFails.add(v[0]); else saveFails.remove(v[0]);
            return Map.of("ok", true);
        });
        t.state("base-diskfail", a -> { diskFails = a.trim().equals("on"); return Map.of("ok", true); });
        t.state("base-upgrade", a -> {
            Player p = Bukkit.getPlayerExact(a.trim());
            return Map.of("ok", upgrade(p, baseOf(p.getUniqueId()).level()));
        });
        t.state("base-down", a -> Map.of("ok", takeDown(Bukkit.getPlayerExact(a.trim()))));
        t.state("base-fall", a -> Map.of("ok", fall(Bukkit.getPlayerExact(a.trim()).getUniqueId())));   // a raid is through
        t.state("base-strangers", a -> Map.of("list", strangers(Bukkit.getPlayerExact(a.trim()))));
        t.state("base-back", a -> {                                     // `<owner> shop|mailbox <id>`
            String[] v = a.trim().split("\\s+");
            Player p = Bukkit.getPlayerExact(v[0]);
            return Map.of("ok", v[1].equals("shop") ? sendShopBack(p, v[2]) : sendMailboxBack(p, v[2]));
        });
        t.state("base-hint", a -> { hintNearBed(Bukkit.getPlayerExact(a.trim())); return Map.of("ok", true); });
        t.state("base-at", a -> {
            String[] v = a.trim().split("\\s+");
            Found f = baseAt(v[0], Integer.parseInt(v[1]), Integer.parseInt(v[2]));
            return Map.of("owner", f == null ? "" : book.get(f.owner()).name());
        });
        t.reset("bases", () -> {
            for (UUID u : List.copyOf(book.all().keySet())) {
                Base b = baseOf(u);
                if (!book.change(u, r -> Rec.NONE)) continue;
                if (b != null) clear(b);
            }
            saveFails.clear();
            diskFails = false;
            crashAt = null;
            beds.clear();
            raids.reset();
            border.hideAll();
        });
    }
}
