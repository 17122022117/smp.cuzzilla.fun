package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.BaseBook;
import fun.cuzzilla.smp.polish.core.ShopItems.Stack;
import fun.cuzzilla.smp.polish.core.ShopTxn;
import fun.cuzzilla.smp.polish.core.TvBook;
import fun.cuzzilla.smp.polish.core.TvBook.Journal;
import fun.cuzzilla.smp.polish.core.TvBook.Rec;
import fun.cuzzilla.smp.polish.core.TvBook.Result;
import fun.cuzzilla.smp.polish.core.TvBook.Tv;
import fun.cuzzilla.smp.polish.core.TvBook.Who;
import fun.cuzzilla.smp.polish.core.TvSpot;
import fun.cuzzilla.smp.polish.core.TvSpot.Cell;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.type.TrapDoor;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockRedstoneEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

/**
 * TVs (docs/TV-PLAN.md): putting one up, making it bigger, taking it down, and its power. What it plays is
 * {@link TvNet}'s business, its parts are {@link TvItems}'.
 * <p>
 * A TV is one item that remembers its size. tvs.yml says which stand where; the blocks (iron trapdoors open without
 * power, a state vanilla never makes) only follow it: missing ones are put back. Which blocks are ours is written into their chunk's own
 * data, saved together with them: a block with that mark and no TV (the world is from before it went, or wasn't loaded then) goes, any other
 * is somebody's build. Every change that moves an item goes through core/TvBook (exactly once, whenever the server dies).
 * <p>
 * Anyone can break a TV outside a base, but nobody gets it that way: it goes back to its builder. So a wall of TVs is
 * no shelter, and an expensive one is no loot.
 */
final class Tvs implements Listener {
    static final NamespacedKey PSEQ = new NamespacedKey("smp", "tv-pseq"), TIER = new NamespacedKey("smp", "tv-tier"), CELLS = new NamespacedKey("smp", "tv-cells");
    private static final Material CELL = Material.IRON_TRAPDOOR;

    /** One part of a price: a {@link TvItems} part ("tv:panel") or a material. */
    record Cost(String what, int count) { }
    record Tier(String name, int w, int h, int range, List<Cost> cost) { }
    record Found(UUID owner, Tv tv) { }

    private final SmpPolish plugin;
    private final File file, playerDir;
    private final TvBook book;
    private final TvItems items;
    private final TvNet net;
    private final Map<UUID, Long> placedAt = new HashMap<>(), roomTold = new HashMap<>();
    private final Set<String> powered = new HashSet<>();
    private final Set<String> saveFails = new HashSet<>();
    /** Whose blocks are all marked in the saved world too, from when on: such a TV needs no place on the list below. Blocks from before the marks
     *  (12-31) got theirs later: a world saved in between has none, so those count only half an hour after. */
    private final Map<TvSpot, Long> marked = new HashMap<>();
    /** Where TVs stood that are gone and weren't {@link #marked}: a world saved before that (a crash) still has their blocks, known only by their looks. */
    private final Set<TvSpot> stood = new java.util.LinkedHashSet<>();
    private final Map<TvSpot, Long> cleaned = new HashMap<>();
    private Set<TvSpot> onDisk = Set.of();
    private boolean broken, diskFails;

    Tvs(SmpPolish plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "tvs.yml");
        this.playerDir = ShopFiles.playerData(Bukkit.getWorlds().isEmpty() ? plugin.getDataFolder()
                : Shops.levelOf(Bukkit.getWorlds().get(0).getWorldFolder()));
        this.book = new TvBook(this::write, this::alert);
        load();
        items = new TvItems(plugin, this);
        net = new TvNet(plugin, this);
        for (Listener l : new Listener[]{this, items, net}) Bukkit.getPluginManager().registerEvents(l, plugin);
        Bukkit.getScheduler().runTaskTimer(plugin, () -> net.measured(this::verify), 20, 1200);
        Bukkit.getScheduler().runTask(plugin, () -> {
            for (World w : Bukkit.getWorlds()) for (Chunk c : w.getLoadedChunks()) sweep(c);
            standing().forEach(f -> stand(f.tv()));
        });
        Bukkit.getScheduler().runTaskTimer(plugin, () -> net.measured(this::handOver), 60, 60);
        Bukkit.getScheduler().runTaskTimer(plugin, () -> net.measured(this::beat), 10, 1);
        if (enabled()) plugin.howTo().add(HowTo.card("tv", p -> item(0)).covers("tv-paste").next(this::openNearest));
        hooks();
    }

    /** The card's button: the page of the TV beside them. */
    private void openNearest(Player p) {
        standing().stream().filter(f -> f.owner().equals(p.getUniqueId()) && f.tv().spot().world().equals(p.getWorld().getName()))
                .filter(f -> Math.hypot(f.tv().spot().midX() - p.getLocation().getX(), f.tv().spot().midZ() - p.getLocation().getZ()) < 24)
                .min(java.util.Comparator.comparingDouble(f -> Math.hypot(f.tv().spot().midX() - p.getLocation().getX(), f.tv().spot().midZ() - p.getLocation().getZ())))
                .ifPresent(f -> net.open(p, f));
    }

    // ------------------------------------------------------------------ settings
    /** The feature at all: off until the owner switches it on (config tvs.enabled). */
    private boolean on;
    private int cable;
    private Object switchesOf;                                          // the config they were read from, like the sizes

    private void switches() {
        var from = plugin.settings().merged();
        if (from == switchesOf) return;
        on = plugin.settings().on("tvs.enabled") && !plugin.sideServer();
        cable = cfg("cable-length", 64);
        switchesOf = from;
    }

    boolean enabled() {
        switches();
        return !broken && on;
    }

    int cableLength() {
        switches();
        return cable;
    }

    boolean on(World w) { return enabled() && plugin.settings().play(w) && (plugin.museum() == null || !plugin.museum().here(w)); }
    int cfg(String k, int def) { return plugin.settings().merged().getInt("tvs." + k, def); }
    long now() { return plugin.clock().millis(); }
    TvItems items() { return items; }
    TvNet net() { return net; }
    TvBook book() { return book; }

    private List<Tier> tiers;
    private Object tiersOf;                                             // the config they were read from

    /** Read once per loaded config: this is asked for every player and every TV several times a second. */
    List<Tier> tiers() {
        var from = plugin.settings().merged();
        if (from == tiersOf) return tiers;
        List<Tier> l = new ArrayList<>();
        for (Map<?, ?> m : from.getMapList("tvs.tiers")) {
            List<Cost> cost = new ArrayList<>();
            if (m.get("cost") instanceof Map<?, ?> c) c.forEach((k, v) -> cost.add(new Cost(String.valueOf(k), ((Number) v).intValue())));
            l.add(new Tier(String.valueOf(m.get("name")), num(m, "w"), num(m, "h"), num(m, "range"), List.copyOf(cost)));
        }
        tiers = List.copyOf(l);
        tiersOf = from;
        return tiers;
    }

    private static int num(Map<?, ?> m, String k) { return ((Number) m.get(k)).intValue(); }

    Tier tier(int i) {
        List<Tier> l = tiers();
        return l.get(Math.max(0, Math.min(l.size() - 1, i)));
    }

    /** The next size, or null at the biggest. */
    Tier next(Tv t) { return t.tier() + 1 < tiers().size() ? tier(t.tier() + 1) : null; }

    private List<Stack> price(Tier t) {
        List<Stack> l = new ArrayList<>();
        for (Cost c : t.cost()) l.add(ShopFiles.stack(costItem(c)).withCount(c.count()));
        return l;
    }

    private ItemStack costItem(Cost c) {
        return c.what().startsWith("tv:") ? items.part(c.what().substring(3), 1) : new ItemStack(Material.valueOf(c.what()));
    }

    String priceText(Tier t) {
        List<String> l = new ArrayList<>();
        for (Cost c : t.cost()) {
            String name = c.what().startsWith("tv:") ? switch (c.what()) {
                case "tv:panel" -> "screen panels";
                default -> c.what().substring(3).replace('_', ' ');
            } : Bases.name(Material.valueOf(c.what()));
            l.add(c.count() + "× " + name);
        }
        return String.join(", ", l);
    }

    // ------------------------------------------------------------------ the item
    ItemStack item(int tier) {
        Tier t = tier(tier);
        ItemStack s = new ItemStack(CELL);
        s.editMeta(m -> {
            m.displayName(TvItems.line(t.name() + (t.name().startsWith("The ") ? "" : " TV"), Brand.GLOW));
            m.lore(List.of(TvItems.line(t.w() + " × " + t.h() + " blocks", Brand.TEXT),
                    TvItems.line("plays YouTube for everyone around it", Brand.IRON),
                    TvItems.line("needs power: a lever beside it · /help tv", Brand.IRON)));
            m.setItemModel(new NamespacedKey("smp", "tv"));
            m.setMaxStackSize(1);
            m.getPersistentDataContainer().set(TIER, PersistentDataType.INTEGER, tier);
        });
        return s;
    }

    /** The size a TV item has; -1 = no TV. */
    int tierOf(ItemStack s) {
        if (s == null || s.getType() != CELL || !s.hasItemMeta()) return -1;
        Integer t = s.getItemMeta().getPersistentDataContainer().get(TIER, PersistentDataType.INTEGER);
        return t == null ? -1 : Math.max(0, Math.min(tiers().size() - 1, t));
    }

    /** One of ours: a TV or a part of one (never an ingredient of a vanilla recipe). */
    boolean isOurs(ItemStack s) { return tierOf(s) >= 0 || TvItems.partOf(s) != null; }

    // ------------------------------------------------------------------ looking them up
    Found byId(String id) {
        for (var e : book.all().entrySet()) for (Tv t : e.getValue().standing()) if (t.id().equals(id)) return new Found(e.getKey(), t);
        return null;
    }

    List<Found> standing() {
        if (standing != null && standingOf == book.version()) return standing;
        List<Found> l = new ArrayList<>();
        book.all().forEach((u, r) -> r.standing().forEach(t -> l.add(new Found(u, t))));
        standingOf = book.version();
        return standing = List.copyOf(l);
    }

    private List<Found> standing;
    private long standingOf;

    /** The TV this block is part of: its place and the record say so, whatever state the trapdoor is in (powered, shut, full of water). */
    Found at(Block b) {
        if (b.getType() != CELL) return null;
        for (Found f : standing())
            if (f.tv().spot().has(b.getX(), b.getY(), b.getZ()) && f.tv().spot().world().equals(b.getWorld().getName())) return f;
        return null;
    }

    /** A screen block without its TV: the world is from before it went (a crash), or half of it wasn't loaded then. It goes soon, and is worth nothing. */
    private boolean leftover(Block b) {
        return isCell(b) && (cells(b.getChunk()).contains(pack(b.getX(), b.getY(), b.getZ())) || stood.stream().anyMatch(s -> s.world().equals(b.getWorld().getName()) && s.has(b.getX(), b.getY(), b.getZ())));
    }

    /** Nothing in the world changes this block: a TV's, a leftover, or (tvs.yml can't be read, so nobody knows) one that looks like ours. */
    private boolean ours(Block b) { return b.getType() == CELL && (at(b) != null || leftover(b) || broken && isCell(b)); }

    /** Their own TV, also where the land has become somebody else's base. */
    boolean builtBy(Player p, Block b) {
        Found f = at(b);
        return f != null && f.owner().equals(p.getUniqueId());
    }

    /** A raid is on here, or this block's wall isn't back yet: that wall comes back, and a TV that was dug would go up again at once. */
    private boolean raided(Location at) {
        if (plugin.bases() == null) return false;
        Bases.Found f = plugin.bases().baseAt(at);
        return f != null && (plugin.bases().raids().running(f.owner()) || plugin.bases().walls().open(f.owner(), at.getBlock()));
    }

    String ownerName(UUID u) { return book.get(u).name(); }
    boolean powered(Tv t) { return powered.contains(t.id()); }

    /** The builder, or an op. */
    boolean owns(Player p, Found f) { return p.getUniqueId().equals(f.owner()) || p.hasPermission("smppolish.admin"); }

    /** May this player choose what plays? */
    boolean controls(Player p, Found f) { return owns(p, f) || invited(p, f); }

    /** Somebody else's TV: does its builder let them choose? */
    boolean invited(Player p, Found f) {
        return switch (f.tv().who()) {
            case ANYONE -> true;
            case FRIENDS -> plugin.friends() != null && plugin.friends().areFriends(p.getUniqueId(), f.owner());
            case ME -> false;
        };
    }

    boolean voting(Found f, boolean on) { return book.change(f.owner(), r -> r.change(f.tv().id(), t -> t.voting(on))); }
    boolean who(Found f, Who w) { return book.change(f.owner(), r -> r.change(f.tv().id(), t -> t.with(w))); }

    void bar(Player p, String key, TagResolver... v) { plugin.messenger().send(p, key, Messenger.Channel.ACTIONBAR, v); }
    void chat(Player p, String key, TagResolver... v) { plugin.messenger().send(p, key, Messenger.Channel.CHAT, v); }

    // ------------------------------------------------------------------ the player side of a change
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
        @Override public void save() { if (!saveFails.contains(p.getName())) p.saveData(); }   // (saveFails: test hook)
        @Override public long savedPseq() { return ShopFiles.savedPseq(playerDir, p.getUniqueId(), PSEQ.toString()); }
    }

    /** A backup is copying the files, or this player's last change never reached theirs (tried again here). */
    private boolean busy(Player p) {
        return !Bukkit.getWorlds().get(0).isAutoSave() || p != null && !book.settle(new Port(p));
    }

    private Result commit(Player p, Stack[] after, UnaryOperator<Rec> to, String op) {
        Result r = book.commit(new Port(p), after, to, op);
        log(op, p, Map.of("result", r.name()));
        return r;
    }

    // ------------------------------------------------------------------ putting one up
    /** The event only says where; the TV goes up a tick later with the item taken in the same step (as with bases). */
    private final Set<UUID> tried = new HashSet<>();

    @EventHandler(priority = EventPriority.LOWEST)
    void onTried(BlockPlaceEvent e) { if (tierOf(e.getItemInHand()) >= 0) tried.add(e.getPlayer().getUniqueId()); }

    /** Where its foot has no room vanilla stops without a word and without asking anybody: then this says what is in the way. */
    @EventHandler(priority = EventPriority.MONITOR)
    void onClick(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getHand() != EquipmentSlot.HAND || tierOf(e.getItem()) < 0
                || e.useItemInHand() == org.bukkit.event.Event.Result.DENY) return;
        Player p = e.getPlayer();
        Block on = e.getClickedBlock();
        if (!p.isSneaking() && on.getType().isInteractable() && on.getType() != CELL) return;       // (a chest opens, nothing is put up)
        Block foot = on.isReplaceable() ? on : on.getRelative(e.getBlockFace());
        Tier t = tier(tierOf(e.getItem()));
        tried.remove(p.getUniqueId());
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (tried.remove(p.getUniqueId()) || !p.isOnline()) return;
            String what = !foot.isReplaceable() ? Bases.name(foot.getType())
                    : !foot.getWorld().getNearbyLivingEntities(foot.getLocation().add(0.5, 0.5, 0.5), 0.5).isEmpty() ? "somebody" : null;
            if (what != null) refuse(p, "tv-blocked", Bases.ph("w", t.w()), Bases.ph("h", t.h()), Bases.ph("what", what),
                    Bases.ph("x", foot.getX()), Bases.ph("y", foot.getY()), Bases.ph("z", foot.getZ()));
        });
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onPlace(BlockPlaceEvent e) {
        if (tierOf(e.getItemInHand()) < 0) return;
        e.setCancelled(true);
        Player p = e.getPlayer();
        if (e.getHand() != EquipmentSlot.HAND) { bar(p, "tv-main-hand"); return; }
        Block b = e.getBlockPlaced();
        Bukkit.getScheduler().runTask(plugin, () -> place(p, b));
    }

    private void place(Player p, Block b) {
        ItemStack held = p.getInventory().getItemInMainHand();
        int tier = tierOf(held);
        if (!p.isOnline() || p.isDead() || tier < 0) return;
        Tier t = tier(tier);
        TvSpot.Face face = TvSpot.Face.valueOf(p.getFacing().getOppositeFace().name());
        TvSpot spot = TvSpot.at(b.getWorld().getName(), b.getX(), b.getY(), b.getZ(), face, t.w(), t.h());
        String no = null;
        if (!on(b.getWorld())) no = "tv-world";
        else if (book.get(p.getUniqueId()).tvs().size() >= cfg("per-player", 3)) no = "tv-limit";
        else if (standing().stream().filter(f -> sameChunk(f.tv().spot(), spot)).count() >= cfg("per-chunk", 4)) no = "tv-chunk";
        if (no != null) { refuse(p, no, Bases.ph("max", cfg(no.equals("tv-chunk") ? "per-chunk" : "per-player", 3))); return; }
        if (!fits(p, spot, null)) return;
        if (busy(p)) { refuse(p, "tv-busy"); return; }
        Port port = new Port(p);
        Stack[] slots = port.storage();
        // (creative keeps its item, like any block)
        Stack[] after = p.getGameMode() == GameMode.CREATIVE ? slots : TvBook.pay(slots, List.of(ShopFiles.stack(held.asOne())), port.heldSlot());
        Tv tv = new Tv(UUID.randomUUID().toString(), spot, tier, Who.FRIENDS);
        marked.put(spot, now());                                         // (whatever comes to stand there gets its mark in the same moment)
        if (after == null || commit(p, after, r -> r.withName(p.getName()).plus(tv), "place") != Result.OK) { bar(p, "tv-failed"); return; }
        stand(tv);
        placedAt.put(p.getUniqueId(), now());
        b.getWorld().playSound(middle(spot), Sound.BLOCK_COPPER_PLACE, SoundCategory.BLOCKS, 1f, 0.8f);
        power(new Found(p.getUniqueId(), tv));
        if (!powered(tv)) {
            bar(p, "tv-placed-dark");
        }
        plugin.howTo().offer(p, "tv");
        net.changed();
        first(p, tier);
    }

    private static boolean sameChunk(TvSpot a, TvSpot b) {
        Cell x = a.foot(), y = b.foot();
        return a.world().equals(b.world()) && x.x() >> 4 == y.x() >> 4 && x.z() >> 4 == y.z() >> 4;
    }

    private void refuse(Player p, String key, TagResolver... v) {
        bar(p, key, v);
        p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, SoundCategory.PLAYERS, 0.5f, 0.6f);
        log("refused", p, Map.of("why", key));
    }

    /** Room for this TV ({@code now} = the smaller one that stands there already). Says what is in the way; takes nothing. */
    private boolean fits(Player p, TvSpot spot, TvSpot now) {
        World w = Bukkit.getWorld(spot.world());
        for (Cell c : spot.cells()) {
            Location at = new Location(w, c.x() + 0.5, c.y() + 0.5, c.z() + 0.5);
            if (plugin.bases() != null && !plugin.bases().mayPlace(p, at)) return false;       // (every part of it, also those that stand there already)
            if (now != null && now.has(c.x(), c.y(), c.z())) continue;
            if (c.y() < w.getMinHeight() || c.y() >= w.getMaxHeight()) { refuse(p, "tv-height"); return false; }
            Block b = w.getBlockAt(c.x(), c.y(), c.z());
            if (!w.getWorldBorder().isInside(at)) { refuse(p, "tv-border"); return false; }
            if (raided(at)) { refuse(p, "tv-raid"); return false; }
            var hanging = w.getNearbyEntitiesByType(org.bukkit.entity.Hanging.class, at, 0.45);
            if (!b.isReplaceable() || TvItems.cable(b) != TvItems.NO_CABLE || !hanging.isEmpty()) {
                String what = hanging.isEmpty() ? Bases.name(b.getType()) : hanging.iterator().next() instanceof org.bukkit.entity.Painting ? "painting" : "item frame";
                refuse(p, "tv-blocked", Bases.ph("w", spot.w()), Bases.ph("h", spot.h()), Bases.ph("what", what),
                        Bases.ph("x", c.x()), Bases.ph("y", c.y()), Bases.ph("z", c.z()));
                return false;
            }
        }
        return true;
    }

    private Location middle(TvSpot s) { return new Location(Bukkit.getWorld(s.world()), s.midX(), s.midY(), s.midZ()); }

    // ------------------------------------------------------------------ bigger / down
    /** Room and rights are looked at first, then the price is paid: a refusal takes nothing. */
    boolean upgrade(Player p, String id, int from) {
        Found f = byId(id);
        if (f == null || !p.getUniqueId().equals(f.owner()) || f.tv().tier() != from || !near(p, f)) return false;
        Tier n = next(f.tv());
        if (n == null) { refuse(p, "tv-biggest"); return false; }
        TvSpot big = f.tv().spot().resized(n.w(), n.h());
        if (!fits(p, big, f.tv().spot())) return false;
        if (busy(p)) { refuse(p, "tv-busy"); return false; }
        Port port = new Port(p);
        Stack[] after = p.getGameMode() == GameMode.CREATIVE ? port.storage() : TvBook.pay(port.storage(), price(n), port.heldSlot());
        if (after == null) { refuse(p, "tv-price", Bases.ph("cost", priceText(n))); return false; }
        Long since = marked.get(f.tv().spot());
        if (since != null) marked.put(big, since);
        if (commit(p, after, r -> r.change(id, t -> t.with(big, from + 1)), "upgrade") != Result.OK) { bar(p, "tv-failed"); return false; }
        stand(byId(id).tv());
        middle(big).getWorld().playSound(middle(big), Sound.BLOCK_SMITHING_TABLE_USE, SoundCategory.BLOCKS, 1f, 0.9f);
        bar(p, "tv-bigger", Bases.ph("w", n.w()), Bases.ph("h", n.h()));
        net.changed();
        first(p, from + 1);
        return true;
    }

    boolean near(Player p, Found f) {
        TvSpot s = f.tv().spot();
        return p.getWorld().getName().equals(s.world()) && !p.isDead()
                && p.getLocation().distanceSquared(middle(s)) <= Math.pow(8 + s.w(), 2);
    }

    /** Into the builder's inventory, as big as it is. */
    boolean takeDown(Player p, String id) {
        Found f = byId(id);
        if (f == null || !p.getUniqueId().equals(f.owner()) || !near(p, f)) return false;
        if (busy(p)) { refuse(p, "tv-busy"); return false; }
        Stack[] after = BaseBook.with(new Port(p).storage(), ShopFiles.stack(item(f.tv().tier())));
        if (after == null) { refuse(p, "tv-room"); return false; }
        if (commit(p, after, r -> r.minus(id), "down") != Result.OK) { bar(p, "tv-failed"); return false; }
        gone(f);
        bar(p, "tv-down");
        return true;
    }

    /**
     * Its blocks go, and what it played. Those in a chunk that isn't loaded now (its builder just teleported there) go by their marks when it
     * comes, and are worth nothing until then (12-31: 144 iron trapdoors). Without marks its place is known and in the file at once instead.
     */
    private void gone(Found f) {
        TvSpot s = f.tv().spot();
        boolean sure = sure(s);
        if (!sure) {
            cleaned.remove(s);                                           // (an older TV's look at the same place doesn't count for this one)
            stood.add(s);
        }
        clear(s, true);
        if (!sure) book.flush();
        powered.remove(f.tv().id());
        net.gone(f.tv().id());
        middle(f.tv().spot()).getWorld().playSound(middle(f.tv().spot()), Sound.BLOCK_COPPER_BREAK, SoundCategory.BLOCKS, 1f, 0.8f);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onBreak(BlockBreakEvent e) {
        Found f = at(e.getBlock());
        Player p = e.getPlayer();
        if (f == null) {
            if (broken && isCell(e.getBlock())) {
                e.setCancelled(true);
                bar(p, "tv-unreadable");
            } else if (leftover(e.getBlock())) {                         // (its builder has the whole TV)
                e.setDropItems(false);
                Set<Long> marks = cells(e.getBlock().getChunk());
                if (marks.remove(pack(e.getBlock().getX(), e.getBlock().getY(), e.getBlock().getZ()))) cells(e.getBlock().getChunk(), marks);
            }
            return;
        }
        e.setCancelled(true);                                            // (what goes, goes with its record)
        if (p.getUniqueId().equals(f.owner())) takeDown(p, f.tv().id()); else giveBack(p, f);
    }

    /** Somebody else got through it (outside a base, or as a raider): all of it goes, and back to its builder. False: not now. */
    boolean giveBack(Player p, Found f) {
        if (busy(null) || !book.change(f.owner(), r -> r.change(f.tv().id(), t -> t.with(null, t.tier())))) { refuse(p, "tv-busy"); return false; }
        gone(f);
        bar(p, "tv-broken", Bases.ph("name", ownerName(f.owner())));
        log("broken", p, Map.of("owner", ownerName(f.owner())));
        return true;
    }

    /** Broken by somebody else: by mail, or into the hands of a builder without a mailbox. */
    private void handOver() {
        if (busy(null)) return;
        for (UUID u : List.copyOf(book.all().keySet())) for (Tv t : book.get(u).tvs()) {
            if (t.spot() != null || book.held(u)) continue;
            ItemStack it = item(t.tier());
            if (plugin.mailboxes().deliver(u, "smp.cuzzilla.fun", "Somebody broke your TV. Here it is, as big as it was.", List.of(it), t.id())) {
                if (book.change(u, r -> r.minus(t.id()))) plugin.mailboxes().forgetReceipt(t.id());
                continue;
            }
            Player p = Bukkit.getPlayer(u);
            if (p == null || p.isDead() || !plugin.settings().play(p.getWorld()) || p.getGameMode() == GameMode.SPECTATOR || busy(p)) continue;
            Stack[] after = BaseBook.with(new Port(p).storage(), ShopFiles.stack(it));
            if (after == null) {
                Long told = roomTold.get(u);
                if (told == null || now() - told > 300_000) {
                    roomTold.put(u, now());
                    chat(p, "tv-back-room");
                }
            } else if (commit(p, after, r -> r.minus(t.id()), "hand-over") == Result.OK) chat(p, "tv-back");
        }
    }

    /** The first biggest one of the season: everybody hears of it once, like of every season first (Milestones). */
    private void first(Player p, int tier) {
        if (tier == 4) plugin.seasonFirst("tv", p);
    }

    // ------------------------------------------------------------------ the blocks in the world
    private static boolean isCell(Block b) { return b.getType() == CELL && isCell((TrapDoor) b.getBlockData()); }
    private static boolean isCell(TrapDoor d) { return d.isOpen() && !d.isPowered(); }

    private static long pack(int x, int y, int z) { return ((long) y << 8) | ((x & 15) << 4) | (z & 15); }

    /** The blocks of this chunk that a TV put there. */
    private static Set<Long> cells(Chunk c) {
        Set<Long> s = new HashSet<>();
        long[] v = c.getPersistentDataContainer().get(CELLS, PersistentDataType.LONG_ARRAY);
        if (v != null) for (long x : v) s.add(x);
        return s;
    }

    private static void cells(Chunk c, Set<Long> s) {
        if (s.isEmpty()) c.getPersistentDataContainer().remove(CELLS);
        else c.getPersistentDataContainer().set(CELLS, PersistentDataType.LONG_ARRAY, s.stream().mapToLong(Long::longValue).toArray());
    }

    /** Every block this TV has or had is marked, also in a world that a crash brings back. */
    private boolean sure(TvSpot s) {
        Long from = marked.get(s);
        return from != null && now() >= from;
    }

    /** Its loaded cells, chunk by chunk (a TV is one block thick: three chunks at most). */
    private static Map<Chunk, List<Block>> loaded(World w, TvSpot s) {
        Map<Chunk, List<Block>> l = new LinkedHashMap<>();
        for (Cell c : s.cells())
            if (w.isChunkLoaded(c.x() >> 4, c.z() >> 4)) l.computeIfAbsent(w.getChunkAt(c.x() >> 4, c.z() >> 4), k -> new ArrayList<>()).add(w.getBlockAt(c.x(), c.y(), c.z()));
        return l;
    }

    private void stand(Tv t) {
        TvSpot s = t.spot();
        World w = Bukkit.getWorld(s.world());
        if (w == null) return;
        BlockFace face = BlockFace.valueOf(s.face().name());
        boolean old = false;
        int there = 0;
        for (var e : loaded(w, s).entrySet()) {
            Set<Long> marks = cells(e.getKey());
            boolean more = false;
            for (Block b : e.getValue()) {
                there++;
                boolean stands = isCell(b) && ((TrapDoor) b.getBlockData()).getFacing() == face;
                if (marks.add(pack(b.getX(), b.getY(), b.getZ()))) {
                    more = true;
                    old |= stands;
                }
                if (stands) continue;
                TrapDoor d = (TrapDoor) CELL.createBlockData();
                d.setFacing(face);
                d.setOpen(true);
                d.setWaterlogged(water(b));
                b.setBlockData(d, false);
            }
            if (more) cells(e.getKey(), marks);
        }
        if (old) marked.put(s, now() + FORGET_MS);
        else if (there == s.w() * s.h()) marked.putIfAbsent(s, now());
    }

    /** By then the world has saved itself several times. */
    private static final long FORGET_MS = 1_800_000;

    private boolean standsAt(World w, int x, int y, int z) {
        return standing().stream().anyMatch(f -> f.tv().spot().has(x, y, z) && f.tv().spot().world().equals(w.getName()));
    }

    /**
     * The screen blocks there that no TV has go. {@code any}: whatever state they are in, for a TV that stood until this moment. All are looked
     * at before the first one goes: that one updates its neighbours, and beside redstone they would no longer look like ours and stay behind
     * (12-30: a block of iron for whoever mined it, and no TV fitted there again).
     */
    private void clear(TvSpot s, boolean any) {
        World w = Bukkit.getWorld(s.world());
        if (w == null) return;
        List<Block> go = new ArrayList<>();
        loaded(w, s).forEach((c, l) -> {
            Set<Long> marks = cells(c);
            boolean less = false;
            for (Block b : l) {
                if (standsAt(w, b.getX(), b.getY(), b.getZ())) continue;
                if (any ? b.getType() == CELL : isCell(b)) go.add(b);
                less |= marks.remove(pack(b.getX(), b.getY(), b.getZ()));
            }
            if (less) cells(c, marks);
        });
        remove(go);
    }

    private static void remove(List<Block> go) {
        for (Block b : go) if (b.getBlockData() instanceof TrapDoor d) b.setType(d.isWaterlogged() ? Material.WATER : Material.AIR);
    }

    /** A chunk came: marked blocks without a TV go, and so does a mark whose block is something else by now. Only while TVs are on. */
    private void sweep(Chunk c) {
        World w = c.getWorld();
        if (broken || !c.getPersistentDataContainer().has(CELLS, PersistentDataType.LONG_ARRAY) || !on(w)) return;
        Set<Long> marks = cells(c), stay = new HashSet<>();
        List<Block> go = new ArrayList<>();
        for (long m : marks) {
            int x = (c.getX() << 4) + (int) (m >> 4 & 15), y = (int) (m >> 8), z = (c.getZ() << 4) + (int) (m & 15);
            if (standsAt(w, x, y, z)) { stay.add(m); continue; }
            Block b = w.getBlockAt(x, y, z);
            if (isCell(b)) go.add(b);
        }
        if (stay.size() == marks.size()) return;
        cells(c, stay);
        remove(go);
    }

    /** Water that belongs there (a source, or poured into the screen): it is there again when the TV goes. Flowing water comes back by itself. */
    private static boolean water(Block b) {
        return b.getBlockData() instanceof TrapDoor d ? d.isWaterlogged()
                : b.getType() == Material.WATER && b.getBlockData() instanceof org.bukkit.block.data.Levelled l && l.getLevel() == 0;
    }

    /**
     * The same for TVs from before the marks (12-31): their blocks are known by their place and looks, for half an hour after the place was
     * loaded, and only while TVs are on.
     */
    private void leftovers() {
        long now = now();
        for (TvSpot s : List.copyOf(stood)) {
            World w = Bukkit.getWorld(s.world());
            if (w == null || !on(w)) continue;
            clear(s, false);
            if (s.cells().stream().allMatch(c -> w.isChunkLoaded(c.x() >> 4, c.z() >> 4))) cleaned.putIfAbsent(s, now);
            // (by then the world has saved itself several times: the place is anybody's again; the file forgets it with its next write)
            Long at = cleaned.get(s);
            if (at != null && now - at > FORGET_MS) {
                stood.remove(s);
                cleaned.remove(s);
            }
        }
    }

    private void verify() {
        book.flush();                                                    // (first: it is what knows the places)
        if (!broken) leftovers();
    }

    @EventHandler
    void onChunk(ChunkLoadEvent e) {
        if (broken || e.isNewChunk()) return;
        Chunk c = e.getChunk();
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!c.isLoaded()) return;
            sweep(c);
            if (stood.stream().anyMatch(s -> in(s, c))) leftovers();
            for (Found f : standing()) if (in(f.tv().spot(), c)) stand(f.tv());
        });
    }

    private static boolean in(TvSpot s, Chunk c) {
        return s.world().equals(c.getWorld().getName()) && s.cells().stream().anyMatch(x -> x.x() >> 4 == c.getX() && x.z() >> 4 == c.getZ());
    }

    // only its record takes a TV away
    @EventHandler(priority = EventPriority.HIGHEST) void onExplode(EntityExplodeEvent e) { e.blockList().removeIf(this::ours); }
    @EventHandler(priority = EventPriority.HIGHEST) void onExplode(BlockExplodeEvent e) { e.blockList().removeIf(this::ours); }
    @EventHandler(ignoreCancelled = true) void onPiston(BlockPistonExtendEvent e) { if (e.getBlocks().stream().anyMatch(this::ours)) e.setCancelled(true); }
    @EventHandler(ignoreCancelled = true) void onPiston(BlockPistonRetractEvent e) { if (e.getBlocks().stream().anyMatch(this::ours)) e.setCancelled(true); }
    @EventHandler(ignoreCancelled = true) void onChange(EntityChangeBlockEvent e) { if (ours(e.getBlock())) e.setCancelled(true); }
    @EventHandler(ignoreCancelled = true) void onDestroy(com.destroystokyo.paper.event.block.BlockDestroyEvent e) { if (ours(e.getBlock())) e.setCancelled(true); }

    /** Redstone beside it doesn't move the panel (a refused change leaves a trapdoor exactly as it is). */
    @EventHandler void onRedstone(BlockRedstoneEvent e) { if (ours(e.getBlock())) e.setNewCurrent(e.getOldCurrent()); }

    @EventHandler(priority = EventPriority.HIGH)
    void onUse(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        Found f = at(e.getClickedBlock());
        if (f == null) return;
        Player p = e.getPlayer();
        if (p.isSneaking() && e.getItem() != null && e.getItem().getType().isBlock()) return;    // building against it
        e.setCancelled(true);
        if (e.getHand() != EquipmentSlot.HAND) return;
        Long placed = placedAt.get(p.getUniqueId());                     // (the click that put it up repeats while held)
        if (placed != null && now() - placed < 1000) return;
        if (!on(p.getWorld())) { bar(p, "tv-world"); return; }
        net.open(p, f);
    }

    // ------------------------------------------------------------------ power
    private static final int MINUTE = 1200;
    private int beat;

    /** Every tick a few of them, because all together were one long tick: is there power (each TV twice a second), are its blocks there (once a minute). */
    private void beat() {
        beat = (beat + 1) % MINUTE;
        List<Found> all = standing();
        for (int i = beat; i < all.size(); i += MINUTE) stand(all.get(i).tv());
        if (beat % 10 >= all.size() || !enabled()) return;
        for (int i = beat % 10; i < all.size(); i += 10) {
            Found f = all.get(i);
            if (net.anyoneNear(f) && Bukkit.getWorld(f.tv().spot().world()) != null) power(f);
        }
    }

    private void power(Found f) {
        TvSpot s = f.tv().spot();
        World w = Bukkit.getWorld(s.world());
        boolean on = items.powered(w, s);
        if (!(on ? powered.add(f.tv().id()) : powered.remove(f.tv().id()))) return;
        w.playSound(middle(s), on ? Sound.BLOCK_BEACON_ACTIVATE : Sound.BLOCK_BEACON_DEACTIVATE, SoundCategory.BLOCKS, 0.5f, 1.8f);
        net.powerChanged(f, on);
    }

    // ------------------------------------------------------------------ coming and going
    @EventHandler
    void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        UUID u = p.getUniqueId();
        book.settle(new Port(p));
        Rec r = book.get(u);
        if (r != Rec.NONE && !r.name().equals(p.getName())) book.change(u, x -> x.withName(p.getName()));
    }

    void shutdown() {
        net.shutdown();
        book.flush();
    }

    // ------------------------------------------------------------------ tvs.yml
    private void alert(String text) {
        plugin.getLogger().severe(text);
        plugin.relay().admin(text);
        log("alert", null, Map.of("text", text));
    }

    private void load() {
        SafeYaml.Loaded l = SafeYaml.load(file, plugin.getLogger());
        Map<UUID, Rec> recs = new LinkedHashMap<>();
        broken = l.broken();
        if (!broken) try {
            recs = fromYaml(l.yaml());
            for (Map<?, ?> m : l.yaml().getMapList("stood")) stood.add(spot(m));
            onDisk = spots(recs);
            for (TvSpot s : markedIn(l.yaml())) marked.put(s, now());
        } catch (RuntimeException e) {
            broken = true;
            plugin.getLogger().log(java.util.logging.Level.SEVERE, "tvs.yml", e);
        }
        if (broken) {                                                    // (never written over: write() refuses)
            plugin.relay().admin("TVs are OFF: tvs.yml can't be read");
            return;
        }
        int[] n = book.load(recs, u -> ShopFiles.savedPseq(playerDir, u, PSEQ.toString()));
        // (a take-down whose end never reached the file, and the file can't be written now: its place is known all the same)
        Set<TvSpot> now = new HashSet<>();
        standing().forEach(f -> now.add(f.tv().spot()));
        for (TvSpot s : onDisk) if (!now.contains(s) && !sure(s)) stood.add(s);
        log("loaded", null, Map.of("kept", n[0], "undone", n[1], "held", n[2]));
    }

    private void write(Map<UUID, Rec> all) throws IOException {
        if (broken) throw new IOException("tvs.yml is broken");
        if (diskFails) throw new IOException("test: disk full");
        Set<TvSpot> now = spots(all), gone = new java.util.LinkedHashSet<>(stood);
        gone.addAll(onDisk);
        gone.removeAll(now);
        gone.removeIf(this::sure);
        YamlConfiguration y = toYaml(all, this::sure);
        y.set("stood", gone.stream().map(Tvs::map).toList());
        SafeYaml.save(y, file);
        gone.stream().filter(s -> !stood.contains(s)).forEach(cleaned::remove);
        stood.clear();
        stood.addAll(gone);
        Set<TvSpot> before = onDisk;
        onDisk = now;
        marked.keySet().removeIf(x -> !now.contains(x) && !before.contains(x));     // (one that just went is still asked about)
    }

    /** Every place a TV has in these records, an open change's old ones too. */
    private static Set<TvSpot> spots(Map<UUID, Rec> all) {
        Set<TvSpot> s = new HashSet<>();
        for (Rec r : all.values()) {
            r.standing().forEach(t -> s.add(t.spot()));
            if (r.journal() != null) for (Tv t : r.journal().before()) if (t.spot() != null) s.add(t.spot());
        }
        return s;
    }

    static YamlConfiguration toYaml(Map<UUID, Rec> all) { return toYaml(all, s -> false); }

    private static YamlConfiguration toYaml(Map<UUID, Rec> all, Predicate<TvSpot> sure) {
        YamlConfiguration y = new YamlConfiguration();
        all.forEach((u, r) -> {
            ConfigurationSection c = y.createSection("players." + u);
            c.set("name", r.name());
            c.set("tvs", list(r.tvs(), sure));
            if (r.journal() == null) return;
            c.set("journal.pseq", r.journal().pseq());
            c.set("journal.op", r.journal().op());
            c.set("journal.before", list(r.journal().before(), sure));
        });
        return y;
    }

    private static List<Map<String, Object>> list(List<Tv> tvs, Predicate<TvSpot> sure) {
        List<Map<String, Object>> l = new ArrayList<>();
        for (Tv t : tvs) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", t.id());
            m.put("tier", t.tier());
            m.put("who", t.who().name());
            m.put("voting", t.voting());
            TvSpot s = t.spot();
            if (s != null) {
                m.putAll(map(s));
                if (sure.test(s)) m.put("marked", true);
            }
            l.add(m);
        }
        return l;
    }

    private static Map<String, Object> map(TvSpot s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("world", s.world());
        m.put("x", s.x());
        m.put("y", s.y());
        m.put("z", s.z());
        m.put("face", s.face().name());
        m.put("w", s.w());
        m.put("h", s.h());
        return m;
    }

    private static TvSpot spot(Map<?, ?> m) {
        return new TvSpot(String.valueOf(m.get("world")), num(m, "x"), num(m, "y"), num(m, "z"), TvSpot.Face.valueOf(String.valueOf(m.get("face"))), num(m, "w"), num(m, "h"));
    }

    /** The places whose blocks all have their marks. */
    private static List<TvSpot> markedIn(YamlConfiguration y) {
        List<TvSpot> l = new ArrayList<>();
        ConfigurationSection s = y.getConfigurationSection("players");
        if (s != null) for (String k : s.getKeys(false)) for (String part : new String[]{"tvs", "journal.before"})
            for (Map<?, ?> m : s.getMapList(k + "." + part)) if (Boolean.TRUE.equals(m.get("marked")) && m.get("world") != null) l.add(spot(m));
        return l;
    }

    static Map<UUID, Rec> fromYaml(YamlConfiguration y) {
        Map<UUID, Rec> recs = new LinkedHashMap<>();
        ConfigurationSection s = y.getConfigurationSection("players");
        if (s != null) for (String k : s.getKeys(false)) {
            ConfigurationSection c = s.getConfigurationSection(k), j = c.getConfigurationSection("journal");
            recs.put(UUID.fromString(k), new Rec(c.getString("name", ""), tvs(c.getMapList("tvs")),
                    j == null ? null : new Journal(j.getLong("pseq"), tvs(j.getMapList("before")), j.getString("op", ""))));
        }
        return recs;
    }

    private static List<Tv> tvs(List<Map<?, ?>> l) {
        List<Tv> out = new ArrayList<>();
        for (Map<?, ?> m : l) out.add(new Tv(String.valueOf(m.get("id")), m.get("world") == null ? null : spot(m), num(m, "tier"), Who.valueOf(String.valueOf(m.get("who"))),
                !Boolean.FALSE.equals(m.get("voting"))));                // (a file from before the switch: on)
        return out;
    }

    // ------------------------------------------------------------------ test hooks
    void log(String event, Player p, Map<String, Object> extra) {
        if (!plugin.testHooks().active()) return;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("event", event);
        if (p != null) m.put("player", p.getName());
        m.putAll(extra);
        plugin.testHooks().log("SMPTV", m);
    }

    private void sleepForKill(String at) {
        log("crash-point", null, Map.of("at", at));
        try {
            Thread.sleep(20_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Test hook: our parts by name, TVs as tv0-tv4, anything else by its type. */
    private Map<String, Object> count(java.util.Collection<ItemStack> l) {
        Map<String, Object> m = new java.util.TreeMap<>();
        for (ItemStack i : l) {
            if (i == null || i.getType().isAir()) continue;
            Integer tier = i.getItemMeta().getPersistentDataContainer().get(TIER, PersistentDataType.INTEGER);
            String part = TvItems.partOf(i), k = tier != null ? "tv" + tier : part != null ? part : i.getType().getKey().getKey();
            m.merge(k, i.getAmount(), (x, y) -> (Integer) x + (Integer) y);
        }
        return m;
    }

    private void hooks() {
        TestHooks t = plugin.testHooks();
        t.state("tvs", a -> {
            List<Map<String, Object>> l = new ArrayList<>();
            book.all().forEach((u, r) -> r.tvs().forEach(x -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", x.id());
                m.put("owner", r.name());
                m.put("tier", x.tier());
                m.put("who", x.who().name());
                m.put("voting", x.voting());
                m.put("spot", x.spot() == null ? null : Map.of("x", x.spot().x(), "y", x.spot().y(), "z", x.spot().z(), "face", x.spot().face().name(), "w", x.spot().w(), "h", x.spot().h()));
                m.put("powered", powered(x));
                m.put("held", book.held(u));
                m.put("cells", x.spot() == null ? 0 : x.spot().cells().stream()
                        .filter(c -> isCell(Bukkit.getWorld(x.spot().world()).getBlockAt(c.x(), c.y(), c.z()))).count());
                m.put("play", net.state(x.id()));
                l.add(m);
            }));
            return Map.of("tvs", l);
        });
        t.state("tv-item", a -> {                                       // `<player> <tier 0-4 | part> [count]`
            String[] v = a.trim().split("\\s+");
            ItemStack it = v[1].matches("\\d") ? item(Integer.parseInt(v[1])) : items.part(v[1], v.length > 2 ? Integer.parseInt(v[2]) : 1);
            Bukkit.getPlayerExact(v[0]).getInventory().addItem(it);
            return Map.of("ok", true);
        });
        t.state("tv-count", a -> count(java.util.Arrays.asList(Bukkit.getPlayerExact(a.trim()).getInventory().getContents())));
        t.state("tv-ground", a -> {                                     // `<x> <z>`: what lies on the ground around there
            String[] v = a.trim().split("\\s+");
            World w = Bukkit.getWorlds().getFirst();
            return count(w.getEntitiesByClass(org.bukkit.entity.Item.class).stream().filter(i -> Math.abs(i.getX() - Integer.parseInt(v[0])) < 24
                    && Math.abs(i.getZ() - Integer.parseInt(v[1])) < 24).map(org.bukkit.entity.Item::getItemStack).toList());
        });
        t.state("tv-block", a -> {                                      // `<x> <y> <z>`: which part that block is
            int[] v = java.util.Arrays.stream(a.trim().split("\\s+")).mapToInt(Integer::parseInt).toArray();
            String part = items.blockPart(Bukkit.getWorlds().getFirst().getBlockAt(v[0], v[1], v[2]));
            return Map.of("part", part == null ? "" : part);
        });
        t.state("tv-lay", a -> {                                        // `<x y z> <x y z>`: cable along a straight line
            int[] v = java.util.Arrays.stream(a.trim().split("\\s+")).mapToInt(Integer::parseInt).toArray();
            for (int x = v[0]; x <= v[3]; x++) for (int y = v[1]; y <= v[4]; y++) for (int z = v[2]; z <= v[5]; z++)
                items.lay(Bukkit.getWorlds().getFirst().getBlockAt(x, y, z));
            return Map.of("ok", true);
        });
        t.state("tv-lookup", a -> { net.asksYouTube = a.trim().equals("on"); return Map.of("ok", true); });
        t.state("tv-recipes", a -> items.checkRecipes());
        t.state("tv-crash", a -> {                                      // the next change stops at this point (kill -9 there)
            TvBook.Point at = TvBook.Point.valueOf(a.trim());
            book.crashAt(at, () -> sleepForKill(at.name()));
            return Map.of("at", at.name());
        });
        t.state("tv-savefail", a -> {
            String[] v = a.trim().split("\\s+");
            if (v[1].equals("on")) saveFails.add(v[0]); else saveFails.remove(v[0]);
            return Map.of("ok", true);
        });
        t.state("tv-old", a -> {                                         // every TV as from before the marks
            for (Found f : standing()) {
                marked.remove(f.tv().spot());
                loaded(Bukkit.getWorld(f.tv().spot().world()), f.tv().spot()).keySet().forEach(c -> cells(c, new HashSet<>()));
            }
            return Map.of("ok", true);
        });
        t.state("tv-mark", a -> {                                        // `<x y z> <x y z>`: these blocks as a TV that is gone left them
            int[] v = java.util.Arrays.stream(a.trim().split("\\s+")).mapToInt(Integer::parseInt).toArray();
            World w = Bukkit.getWorlds().getFirst();
            for (int x = v[0]; x <= v[3]; x++) for (int y = v[1]; y <= v[4]; y++) for (int z = v[2]; z <= v[5]; z++) {
                Chunk c = w.getChunkAt(x >> 4, z >> 4);
                Set<Long> marks = cells(c);
                marks.add(pack(x, y, z));
                cells(c, marks);
            }
            return Map.of("ok", true);
        });
        t.state("tv-marks", a -> {                                       // `<x> <z>`: how many blocks of that chunk are marked; -1 = not loaded
            String[] v = a.trim().split("\\s+");
            World w = Bukkit.getWorlds().getFirst();
            int x = Integer.parseInt(v[0]) >> 4, z = Integer.parseInt(v[1]) >> 4;
            return Map.of("n", w.isChunkLoaded(x, z) ? cells(w.getChunkAt(x, z)).size() : -1);
        });
        t.state("tv-diskfail", a -> { diskFails = a.trim().equals("on"); return Map.of("ok", true); });
        t.state("tv-upgrade", a -> {                                    // `<player> <id>`
            String[] v = a.trim().split("\\s+");
            return Map.of("ok", upgrade(Bukkit.getPlayerExact(v[0]), v[1], byId(v[1]).tv().tier()));
        });
        t.state("tv-down", a -> {
            String[] v = a.trim().split("\\s+");
            return Map.of("ok", takeDown(Bukkit.getPlayerExact(v[0]), v[1]));
        });
        t.reset("tvs", () -> {
            for (UUID u : List.copyOf(book.all().keySet())) {
                List<Tv> were = book.get(u).standing();
                if (!book.change(u, r -> Rec.NONE)) continue;
                for (Tv x : were) gone(new Found(u, x));
            }
            powered.clear();
            saveFails.clear();
            diskFails = false;
            net.reset();
        });
    }
}
