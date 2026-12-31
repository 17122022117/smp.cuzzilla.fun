package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.Alarm;
import fun.cuzzilla.smp.polish.core.BaseBook;
import fun.cuzzilla.smp.polish.core.BaseBook.Base;
import fun.cuzzilla.smp.polish.core.BaseBook.Journal;
import fun.cuzzilla.smp.polish.core.BaseBook.Kind;
import fun.cuzzilla.smp.polish.core.BaseBook.Owed;
import fun.cuzzilla.smp.polish.core.BaseBook.Rec;
import fun.cuzzilla.smp.polish.core.BaseLand;
import fun.cuzzilla.smp.polish.core.BaseKept;
import fun.cuzzilla.smp.polish.core.BaseRules;
import fun.cuzzilla.smp.polish.core.BaseRules.Area;
import fun.cuzzilla.smp.polish.core.BaseRules.Verdict;
import fun.cuzzilla.smp.polish.core.BaseShield;
import fun.cuzzilla.smp.polish.core.ShopItems.Stack;
import fun.cuzzilla.smp.polish.core.ShopTxn;
import fun.cuzzilla.smp.polish.core.Turrets;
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
 * Bases (docs/FRIENDS-BASES-PLAN.md § 3-5, 9; docs/BASE-PROTECTION.md): one block claims a square of land for its owner and their
 * friends. Inside it only they build, break, open things, put up shops and mailboxes ({@link BaseGuard}), and the owner can
 * send a stranger's back to them. It holds until a raid breaks the block ({@link BaseRaids}).
 * <p>
 * The block is bedrock wearing a model (an item display), so nothing in the game moves or destroys it; bases.yml says
 * which blocks are bases, and a missing one is put back. The rules are core/BaseRules', the raid's clock core/BaseRaid's,
 * and every change that moves an item goes through core/BaseBook (exactly once, whenever the server dies). The menus are
 * {@link BaseMenu}'s, the border {@link BaseBorder}'s, raids {@link BaseRaids}', their holes {@link BaseWalls}'.
 * <p>
 * For {@link BaseAlarm} and {@link BaseTurrets}: {@link #baseAt}, {@link #allowed}, and {@link #listen} for a base that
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
    private final BaseWalls walls;
    private final BaseItems items;
    private final BaseJammer jammer;
    private final BaseSpots spots;
    private final BaseGuard guard;
    private BaseAlarm alarm;                                 // (null while the file is read)
    private BaseTurrets turrets;                             // (the same)
    private final Map<String, Object> rest = new LinkedHashMap<>();      // (a newer version's, beside "players" and "gone")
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
        items = new BaseItems(plugin, this);
        spots = new BaseSpots(plugin, this);
        jammer = new BaseJammer(plugin, this);
        walls = new BaseWalls(plugin, this);
        raids = new BaseRaids(plugin, this, walls);
        guard = new BaseGuard(plugin, this);
        alarm = new BaseAlarm(plugin, this);
        turrets = new BaseTurrets(plugin, this);
        if (!broken) walls.load();
        plugin.howTo().add(HowTo.card("base", p -> item(0)).next(p -> {
            Base b = baseOf(p.getUniqueId());
            if (b != null) border.show(p, area(b), false, 30);
        }));
        for (Listener l : new Listener[]{this, border, menu, items, walls, raids, guard, alarm, turrets}) Bukkit.getPluginManager().registerEvents(l, plugin);
        Bukkit.getScheduler().runTaskTimer(plugin, () -> land = null, 20, 20);      // (sizes and switches from the config)
        Bukkit.getScheduler().runTaskTimer(plugin, this::verify, 20, 1200);
        Bukkit.getScheduler().runTaskTimer(plugin, this::handOver, 60, 60);
        Bukkit.getScheduler().runTaskTimer(plugin, this::walk, 10, 10);
        Bukkit.getScheduler().runTaskTimer(plugin, this::nearBedHints, 1200, 1200);
        hooks();
    }

    // ------------------------------------------------------------------ for other features

    void listen(Events e) { listeners.add(e); }

    /** The base this block of land belongs to, or null. */
    Found baseAt(Location l) { return l.getWorld() == null ? null : at(l.getWorld(), l.getBlockX(), l.getBlockZ()); }

    Found at(Block b) { return at(b.getWorld(), b.getX(), b.getZ()); }

    /**
     * The base this block counts to when {@code p} breaks it, or null. All of a TV goes at once, so all of it counts to every base a part of
     * it lies in, now or later: of those the first they have no business in, one they aren't raiding before one they are.
     */
    Found at(Player p, Block b) {
        Tvs.Found tv = plugin.tvs() == null ? null : plugin.tvs().at(b);
        if (tv == null) return at(b);
        Found any = null, raided = null;
        for (var c : tv.tv().spot().cells()) {
            Found f = at(b.getWorld(), c.x(), c.z());
            if (f == null) continue;
            any = f;
            if (guard.foreign(p, f) == null) continue;
            if (!raids.mayRaid(p, f.owner())) return f;
            raided = f;
        }
        return raided != null ? raided : any;
    }

    /** The base this player is raiding that this very block lies in, or null. */
    UUID raidedAt(Player p, Block b) {
        Found f = at(b);
        return f != null && guard.foreign(p, f) != null && raids.mayRaid(p, f.owner()) ? f.owner() : null;
    }

    /** Somebody else's base that this player isn't raiding: a raid next door leads nowhere in there. */
    boolean closed(Player p, Block b) {
        Found f = at(b);
        return guard.foreign(p, f) != null && !raids.mayRaid(p, f.owner());
    }

    /** The same one for the same base until something changes: two of them can be compared with ==. */
    Found at(World w, int x, int z) {
        BaseLand<Found> l = land().get(w);
        return l == null ? null : l.at(x, z);
    }

    /** No base at all in this world. */
    boolean wild(World w) { return !land().containsKey(w); }

    private Map<World, BaseLand<Found>> land;

    private Map<World, BaseLand<Found>> land() {
        if (land != null) return land;
        Map<World, List<BaseLand.Plot<Found>>> by = new java.util.IdentityHashMap<>();
        for (var e : book.all().entrySet()) {
            Base b = e.getValue().base();
            World w = b == null ? null : Bukkit.getWorld(b.world());
            if (w == null || !on(w)) continue;
            Area a = area(b);
            by.computeIfAbsent(w, k -> new ArrayList<>()).add(new BaseLand.Plot<>(a.x() - a.r(), a.z() - a.r(), a.x() + a.r(), a.z() + a.r(), new Found(e.getKey(), b)));
        }
        Map<World, BaseLand<Found>> m = new java.util.IdentityHashMap<>();
        by.forEach((w, l) -> m.put(w, new BaseLand<>(l)));
        return land = m;
    }

    /** Could this player open this container, as far as bases go (quick-stack and peek reach into closed ones)? */
    boolean mayOpen(Player p, Block b) { return p.getGameMode() == GameMode.CREATIVE || allowed(p.getUniqueId(), b.getLocation()) || BaseGuard.own(p, b); }

    /** Where this player's grave goes: where they died, or beside the base when they died in somebody else's. */
    Location graveNear(Player p) {
        Location l = p.getLocation();
        for (int i = 0; i < 8; i++) {                                    // (a base next to a base next to a base)
            Found f = baseAt(l);
            if (f == null || ours(p.getUniqueId(), f.owner())) break;
            Area a = area(f.base());
            double dx = l.getX() - a.x(), dz = l.getZ() - a.z();
            if (Math.abs(dx) >= Math.abs(dz)) l.setX(a.x() + (dx < 0 ? -1 : 1) * (a.r() + 3) + 0.5);
            else l.setZ(a.z() + (dz < 0 ? -1 : 1) * (a.r() + 3) + 0.5);
            if (l.getWorld().getEnvironment() != World.Environment.NETHER) l.setY(l.getWorld().getHighestBlockYAt(l) + 1);
        }
        return l;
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
        guard.tell(p, baseAt(at));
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

    /** The base whose alarm this block is. */
    Found alarmOf(Block b) {
        if (b == null || b.getType() != BLOCK) return null;
        String k = key(b);
        for (var e : book.all().entrySet()) {
            Alarm a = e.getValue().alarm();
            if (a.up() && a.key().equals(k) && e.getValue().base() != null) return new Found(e.getKey(), e.getValue().base());
        }
        return null;
    }

    /** A turret, of whichever base. */
    boolean isTurret(Block b) { return turrets != null && turrets.at(b) != null; }

    static String key(Block b) { return b.getWorld().getName() + ":" + b.getX() + ":" + b.getY() + ":" + b.getZ(); }

    /** A base block, an alarm or a turret, not the world's own bedrock. */
    boolean isOurs(Block b) { return blockOf(b) != null || alarmOf(b) != null || isTurret(b); }

    // ------------------------------------------------------------------ settings

    boolean on(World w) {
        return !broken && plugin.settings().on("bases.enabled") && plugin.settings().play(w) && !plugin.sideServer()
                && (plugin.museum() == null || !plugin.museum().here(w));
    }

    boolean enabled() { return plugin.settings().on("bases.enabled") && !plugin.sideServer(); }

    boolean alarmsOn() { return plugin.settings().on("bases.alarm.enabled"); }

    boolean turretsOn() { return plugin.settings().on("bases.turret.enabled"); }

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
    BaseWalls walls() { return walls; }
    BaseItems items() { return items; }
    BaseJammer jammer() { return jammer; }
    BaseSpots spots() { return spots; }
    BaseGuard guard() { return guard; }
    BaseAlarm alarm() { return alarm; }
    BaseTurrets turrets() { return turrets; }
    BaseMenu menu() { return menu; }

    /** "2 d 4 h", "23 h", "20 min": as much as anybody wants to know. */
    static String time(long ms) {
        long min = Math.max(1, (ms + 59_999) / 60_000), h = min / 60, d = h / 24;
        if (d > 0) return d + " d" + (h % 24 > 0 ? " " + h % 24 + " h" : "");
        return h > 0 ? h + " h" + (min % 60 > 0 && h < 3 ? " " + min % 60 + " min" : "") : min + " min";
    }

    // ------------------------------------------------------------------ the item
    ItemStack item(int level) {
        Level l = level(level);
        ItemStack s = new ItemStack(BLOCK);
        s.editMeta(m -> {
            m.displayName(line("Base Block", Brand.GLOW));
            m.lore(List.of(
                    line(l.side() + " × " + l.side() + " blocks around it, bottom to top", Brand.TEXT),
                    line("only you + friends can break, build and open chests there", Brand.IRON),
                    line("hold it to see the border, then place it", Brand.IRON)));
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

    Stack[] slots(Player p) { return new Port(p).storage(); }

    BaseBook.Result commit(Player p, Stack[] after, java.util.function.UnaryOperator<Rec> to, String op) {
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

    /** A base fell here a moment ago: its land is nobody's for as long as its owner has to wait. */
    private boolean ruin(Area a) {
        for (Rec r : book.all().values()) {
            Base b = r.shield().ruin();
            if (b == null || r.noBaseUntil() <= now() || !b.world().equals(a.world())) continue;
            Area o = area(b);
            if (Math.abs(o.x() - a.x()) <= o.r() + a.r() && Math.abs(o.z() - a.z()) <= o.r() + a.r()) return true;
        }
        return false;
    }

    /** The land itself: null when a base of this owner with this area may be here. */
    private String fits(UUID owner, World w, Area a) {
        List<BaseRules.Other> others = new ArrayList<>();
        book.all().forEach((u, r) -> { if (r.base() != null) others.add(new BaseRules.Other(u, area(r.base()))); });
        Location spawn = w.getSpawnLocation();
        Verdict v = BaseRules.check(owner, a, spawn.getBlockX(), spawn.getBlockZ(), spawnDistance(w), cfg("bed-distance", 48), others,
                allBeds(), (x, y) -> plugin.friends() != null && plugin.friends().areFriends(x, y));
        return switch (v) {
            case OK -> ruin(a) ? "base-ruin" : null;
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
        Bukkit.getScheduler().runTask(plugin, () -> look(p, b));
    }

    private final Set<UUID> looking = new java.util.HashSet<>();

    /** First everything that is known at once, then the land itself (what stands on it), then it goes up. */
    private void look(Player p, Block b) {
        ItemStack held = p.getInventory().getItemInMainHand();
        if (!p.isOnline() || p.isDead() || !isBaseItem(held) || looking.contains(p.getUniqueId())) return;
        int level = levelOf(held);
        if (refusal(p, b.getWorld(), b.getX(), b.getZ(), level) != null) { place(p, b, null); return; }
        looking.add(p.getUniqueId());
        spots.check(p.getUniqueId(), b.getWorld(), new Area(b.getWorld().getName(), b.getX(), b.getZ(), level(level).radius()), no -> {
            looking.remove(p.getUniqueId());
            place(p, b, no);
        });
    }

    private void place(Player p, Block b, String land) {
        ItemStack held = p.getInventory().getItemInMainHand();
        if (!p.isOnline() || p.isDead() || !isBaseItem(held) || !b.isReplaceable()) return;
        int level = levelOf(held);
        String no = refusal(p, b.getWorld(), b.getX(), b.getZ(), level);
        if (no == null) no = land;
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
        boolean free = book.get(p.getUniqueId()).shield().free();
        if (after == null || commit(p, after, r -> r.withName(p.getName()).withBase(base).withNoBaseUntil(0)
                .withShield(r.shield().placed(now(), jammer.freeMs(), jammer.breakMs())), "place") != BaseBook.Result.OK) {
            bar(p, "base-failed");
            return;
        }
        stand(p.getUniqueId());
        placedAt.put(p.getUniqueId(), now());
        b.getWorld().playSound(b.getLocation().add(0.5, 0.5, 0.5), Sound.BLOCK_BEACON_ACTIVATE, SoundCategory.BLOCKS, 0.8f, 1.2f);
        border.show(p, area(base), false, 20);
        chat(p, "base-placed", ph("side", level(level).side()));
        if (free) chat(p, "base-jam-free", ph("time", time(book.get(p.getUniqueId()).shield().jamUntil() - now())));
        plugin.howTo().offer(p, "base");
        for (Events l : listeners) l.started(p.getUniqueId(), base);
    }

    // ------------------------------------------------------------------ bigger / down
    /** Why it can't grow right now, or null. */
    String upgradeRefusal(Player p, Base b) {
        Level n = next(b);
        World w = Bukkit.getWorld(b.world());
        if (n == null) return "base-biggest";
        if (raids.running(p.getUniqueId())) return "base-down-raid";
        if (w == null || !on(w)) return "base-world";
        return fits(p.getUniqueId(), w, new Area(b.world(), b.x(), b.z(), n.radius()));
    }

    /** What stands on the bigger land is looked at first, then {@link #upgrade}. */
    void grow(Player p, int from) {
        Base b = baseOf(p.getUniqueId());
        World w = b == null ? null : Bukkit.getWorld(b.world());
        Level n = b == null ? null : next(b);
        if (w == null || n == null || b.level() != from || upgradeRefusal(p, b) != null) { upgrade(p, from); return; }
        spots.check(p.getUniqueId(), w, new Area(b.world(), b.x(), b.z(), n.radius()), no -> {
            if (no != null) { bar(p, no, values(p)); log("refused", p, Map.of("why", no)); } else if (p.isOnline()) upgrade(p, from);
        });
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
        String no = raids.running(p.getUniqueId()) ? "base-down-raid" : walls.restoring(p.getUniqueId()) || busy(p) || !turrets.write(p.getUniqueId()) ? "base-busy" : null;
        Alarm a = book.get(p.getUniqueId()).alarm();
        Stack[] after = no != null ? null : BaseBook.with(new Port(p).storage(), ShopFiles.stack(item(b.level())));
        if (after != null && a.up()) after = BaseBook.with(after, ShopFiles.stack(items.alarm()));     // (its alarm comes along, in the same step)
        List<Turrets.One> guns = book.get(p.getUniqueId()).turrets().all();
        for (Turrets.One t : guns) if (after != null) after = BaseBook.with(after, ShopFiles.stack(items.turret(t.rounds())));     // (and its turrets, with their rounds)
        if (no == null && after == null) no = guns.isEmpty() ? "base-down-room" : "base-down-room-more";
        if (no != null) { bar(p, no, ph("count", 1 + (a.up() ? 1 : 0) + guns.size())); return false; }
        if (commit(p, after, r -> r.withBase(null).withAlarm(r.alarm().down()).withTurrets(r.turrets().down()), "down") != BaseBook.Result.OK) { bar(p, "base-failed"); return false; }
        clear(b);
        if (a.up()) clear(a);
        guns.forEach(this::clear);
        bar(p, "base-down");
        p.playSound(p.getLocation(), Sound.BLOCK_BEACON_DEACTIVATE, SoundCategory.PLAYERS, 0.7f, 1.2f);
        for (Events l : listeners) l.ended(p.getUniqueId(), b, false);
        return true;
    }

    /** The raid is through: the block is on its way back to its owner, and they can't put one up for a while. False: it
     *  couldn't be written (nothing happened, try again). */
    boolean fall(UUID owner, UUID starter, String charge) {
        if (busy(null) || !turrets.write(owner)) return false;
        Rec r = book.get(owner);
        Base b = r.base();
        if (b == null) return false;
        String id = UUID.randomUUID().toString(), alarmId = UUID.randomUUID().toString();
        Alarm a = r.alarm();
        long until = now() + cfg("lock-minutes", 60) * 60_000L;
        boolean online = Bukkit.getPlayer(owner) != null;
        if (!settle(owner, x -> {
            Rec n = x.withBase(null).plus(new Owed(id, Kind.BASE, b.level(), null, true)).withNoBaseUntil(until).withShield(x.shield().fell(b));
            if (a.up()) n = n.plus(new Owed(alarmId, Kind.ALARM, 0, null, true)).withAlarm(x.alarm().down());
            for (Turrets.One t : x.turrets().all()) n = n.plus(new Owed(UUID.randomUUID().toString(), Kind.TURRET, t.rounds(), null, true));
            n = n.withTurrets(x.turrets().down());
            return online ? n : n.tell("base-news-fell").tell("base-fell-safe").tell("base-fell-next");
        }, starter, charge)) return false;
        crash("fell");
        clear(b);
        if (a.up()) clear(a);
        r.turrets().all().forEach(this::clear);
        for (Events l : listeners) l.ended(owner, b, true);
        return true;                                                     // (handOver, within 3 s: after the line that it fell)
    }

    /** What the lines after a fall say about time. */
    TagResolver[] fellValues() { return new TagResolver[]{ph("time", time(cfg("lock-minutes", 60) * 60_000L)), ph("free", time(jammer.freeMs()))}; }

    /** The end of a raid: the owner's record and the charge that is used up now, in one write. */
    boolean settle(UUID owner, java.util.function.UnaryOperator<Rec> to, UUID starter, String charge) {
        Map<UUID, java.util.function.UnaryOperator<Rec>> all = new LinkedHashMap<>();
        all.put(owner, to);
        if (charge != null) all.put(starter, r -> r.minus(charge));
        return book.change(all);
    }

    // ------------------------------------------------------------------ things on their way back
    /** Whatever is owed: a base block by mail (or into the hands of an owner without a mailbox), a sent-back mailbox into
     *  the hands of its owner. */
    private void handOver() {
        if (busy(null)) return;
        for (UUID u : List.copyOf(book.all().keySet())) {
            for (Owed o : List.copyOf(book.get(u).owed())) {
                if (!o.ready() || book.held(u)) continue;
                ItemStack it = switch (o.kind()) {
                    case BASE -> item(o.level());
                    case MAILBOX -> plugin.mailboxes().item();
                    case CHARGE -> items.charge();
                    case ALARM -> items.alarm();
                    case TURRET -> items.turret(o.level());
                    case ROUNDS -> plugin.guns().ammo("rifle", 1);
                };
                // (rounds are the one thing that comes in stacks)
                List<ItemStack> all = new ArrayList<>();
                for (int left = o.kind() == Kind.ROUNDS ? o.level() : 1; left > 0; left -= it.getMaxStackSize()) all.add(it.asQuantity(Math.min(left, it.getMaxStackSize())));
                String letter = switch (o.kind()) {
                    case BASE -> "Your base fell. Here is its block, as big as it was.";
                    case MAILBOX -> "Your mailbox came back.";
                    case CHARGE -> "The server restarted during your raid. Here is your breach charge.";
                    case ALARM -> "Your base fell. Here is its alarm: it works again in your next base.";
                    case TURRET -> "Your base fell. Here is one of its turrets, with the rounds that were left in it.";
                    case ROUNDS -> "The turret didn't take these rounds. Here they are.";
                };
                // the mail remembers which of these it has taken in, in the same write: a crash between the two files
                // can't send one twice
                if (plugin.mailboxes().deliver(u, "smp.cuzzilla.fun", letter, all, o.id())) {
                    crash("mailed");
                    if (book.change(u, r -> r.minus(o.id()))) plugin.mailboxes().forgetReceipt(o.id());
                    log("mailed", null, Map.of("kind", o.kind().name(), "to", book.get(u).name()));
                    continue;
                }
                Player p = Bukkit.getPlayer(u);
                if (p == null || p.isDead() || !plugin.settings().play(p.getWorld()) || p.getGameMode() == GameMode.SPECTATOR || busy(p)) continue;
                Stack[] after = new Port(p).storage();
                for (ItemStack s : all) if (after != null) after = BaseBook.with(after, ShopFiles.stack(s));
                String what = switch (o.kind()) { case BASE -> "base block"; case MAILBOX -> "mailbox"; case CHARGE -> "breach charge"; case ALARM -> "base alarm"; case TURRET -> "base turret"; case ROUNDS -> "rifle rounds"; };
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
    /** A block of ours, wearing this model. {@code name}: the client's look-at panel names the block by it. */
    private record Spot(String world, int x, int y, int z, Material block, NamespacedKey model, String name) {
        String key() { return world + ":" + x + ":" + y + ":" + z; }
        boolean in(String w, int cx, int cz) { return world.equals(w) && x >> 4 == cx && z >> 4 == cz; }
    }

    /** The base block, the alarm and the turrets of this record, as far as they stand. */
    private List<Spot> spotsOf(Rec r) {
        List<Spot> l = new ArrayList<>();
        Base b = r.base();
        Alarm a = r.alarm();
        if (b != null) l.add(new Spot(b.world(), b.x(), b.y(), b.z(), BLOCK, MODEL, "Base Block"));
        if (a.up()) l.add(new Spot(a.world(), a.x(), a.y(), a.z(), BLOCK, alarm != null && alarm.broken(a) ? BaseItems.ALARM_BROKEN : a.on() ? BaseItems.ALARM : BaseItems.ALARM_OFF, "Base Alarm"));
        for (Turrets.One t : r.turrets().all()) l.add(new Spot(t.world(), t.x(), t.y(), t.z(), BaseTurrets.BLOCK, BaseItems.TURRET_FOOT, "Base Turret"));
        return l;
    }

    /** Puts up whatever this player has standing (again), as it should look now. */
    void stand(UUID owner) { spotsOf(book.get(owner)).forEach(this::stand); }

    private void stand(Spot b) {
        World w = Bukkit.getWorld(b.world());
        if (w == null || !w.isChunkLoaded(b.x() >> 4, b.z() >> 4)) return;
        Block bl = w.getBlockAt(b.x(), b.y(), b.z());
        if (bl.getType() != b.block()) bl.setType(b.block(), false);
        boolean turret = b.block() == BaseTurrets.BLOCK;
        if (turret && turrets != null) turrets.stand(b.key());
        ItemDisplay there = look(w, b.x(), b.y(), b.z());
        if (there != null && b.model().equals(there.getItemStack().getItemMeta().getItemModel())) return;
        ItemStack model = new ItemStack(b.block());
        model.editMeta(m -> {
            m.setItemModel(b.model());
            m.displayName(Component.text(b.name()));
        });
        if (there != null) { there.setItemStack(model); return; }
        w.spawn(new Location(w, b.x() + 0.5, b.y() + 0.5, b.z() + 0.5), ItemDisplay.class, d -> {
            d.setItemStack(model);
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            d.setTransformation(new org.bukkit.util.Transformation(new org.joml.Vector3f(), new org.joml.AxisAngle4f(),
                    new org.joml.Vector3f(1.004f, 1.004f, 1.004f), new org.joml.AxisAngle4f()));
            if (!turret) d.setBrightness(new Display.Brightness(15, 15));   // (inside a solid block it's dark)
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
    void clear(Alarm a) { clear(a.world(), a.x(), a.y(), a.z()); }
    void clear(Turrets.One t) { clear(t.world(), t.x(), t.y(), t.z()); turrets.sync(); }

    private void clear(String world, int x, int y, int z) {
        World w = Bukkit.getWorld(world);
        if (w == null || !w.isChunkLoaded(x >> 4, z >> 4)) return;
        for (Rec r : book.all().values())
            for (Spot s : spotsOf(r)) if (s.key().equals(world + ":" + x + ":" + y + ":" + z)) return;
        ItemDisplay d = look(w, x, y, z);
        if (d != null) d.remove();
        Block b = w.getBlockAt(x, y, z);
        if (b.getType() == BLOCK || b.getType() == BaseTurrets.BLOCK) b.setType(Material.AIR, false);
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
        for (Rec r : book.all().values()) spotsOf(r).forEach(this::stand);
        book.flush();
    }

    @EventHandler
    void onChunk(ChunkLoadEvent e) {
        String w = e.getWorld().getName();
        int cx = e.getChunk().getX(), cz = e.getChunk().getZ();
        for (var r : book.all().entrySet())
            if (spotsOf(r.getValue()).stream().anyMatch(s -> s.in(w, cx, cz))) {
                UUID u = r.getKey();
                Bukkit.getScheduler().runTask(plugin, () -> stand(u));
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
        int jam = items.jammerOf(e.getItem());
        if (jam >= 0 && ours(p.getUniqueId(), f.owner())) {
            if (p.getUniqueId().equals(f.owner())) jammer.use(p, jam); else bar(p, "base-jam-friend");
            return;
        }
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
            var words = plugin.settings().messages();                     // (a newer version's news waits for its words)
            List<String> news = new ArrayList<>(new LinkedHashSet<>(book.get(u).news().stream().filter(words::containsKey).toList()));
            if (news.isEmpty() || book.held(u)) return;
            // said first, then written down that it was: a crash in between says it twice, it is never lost
            for (String k : news) chat(p, k, fellValues());
            crash("heard");
            book.change(u, x -> x.withNews(x.news().stream().filter(k -> !words.containsKey(k)).toList()));
        }, 120);
    }

    @EventHandler
    void onQuit(PlayerQuitEvent e) {
        Player p = e.getPlayer();
        beds.put(p.getUniqueId(), p.getRespawnLocation(false));
        placedAt.remove(p.getUniqueId());
        looking.remove(p.getUniqueId());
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
                rest.putAll(others(l.yaml(), Set.of("players", "gone")));
            } catch (RuntimeException e) {
                broken = true;
                plugin.getLogger().log(java.util.logging.Level.SEVERE, "bases.yml", e);
            }
        } else broken = true;
        if (broken) {                                                    // (never written over: Bases.write refuses)
            plugin.relay().admin("bases are OFF: bases.yml can't be read");
            return;
        }
        Set<String> later = new java.util.TreeSet<>();
        int entries = 0;
        for (Rec r : recs.values()) for (Rec x : r.journal() == null ? List.of(r) : List.of(r, r.journal().before())) {
            BaseKept k = x.kept();
            entries += k.size();
            later.addAll(k.record().keySet());
            k.base().keySet().forEach(n -> later.add("base." + n));
            k.shield().keySet().forEach(n -> later.add("shield." + n));
            k.alarm().keySet().forEach(n -> later.add("alarm." + n));
            k.owed().forEach(o -> later.add("owed " + o.get("kind")));
        }
        entries += rest.size();
        later.addAll(rest.keySet());
        if (entries > 0) plugin.getLogger().warning("bases.yml: " + entries + " entries of a newer version are kept as they are, and do nothing here: " + String.join(", ", later));
        recs.values().forEach(r -> {
            spotsOf(r).forEach(s -> written.add(s.key()));
            // (a change that was open when the server died: the place it left is empty once it is settled)
            if (r.journal() != null) spotsOf(r.journal().before()).forEach(s -> written.add(s.key()));
        });
        int[] n = book.load(recs, u -> ShopFiles.savedPseq(playerDir, u, PSEQ.toString()));
        // turrets whose base isn't there any more: it went while an older version ran, which knows no turrets. They go back to their owner
        for (var e : Map.copyOf(book.all()).entrySet()) {
            Base b = e.getValue().base();
            List<Turrets.One> alone = e.getValue().turrets().all().stream().filter(t -> b == null || !area(b).contains(t.world(), t.x(), t.z())).toList();
            if (alone.isEmpty() || book.held(e.getKey())) continue;
            book.change(e.getKey(), r -> {
                for (Turrets.One t : alone) r = r.withTurrets(r.turrets().minus(t.key())).plus(new Owed(UUID.randomUUID().toString(), Kind.TURRET, t.rounds(), null, true));
                return r;
            });
            log("turrets-back", null, Map.of("owner", e.getValue().name(), "count", alone.size()));
        }
        // a mailbox that was being sent back when the server died: gone = it's owed, still there = it isn't
        for (var e : Map.copyOf(book.all()).entrySet())
            for (Owed o : e.getValue().owed())
                if (!o.ready() && o.kind() == Kind.CHARGE) {               // a raid ran when the server stopped: it is over, nobody lost
                    book.change(e.getKey(), r -> r.withOwed(r.owed().stream().map(x -> x.id().equals(o.id()) ? x.confirmed() : x).toList()).tell("base-news-charge"));
                    book.change(UUID.fromString(o.box()), r -> r.tell("base-news-restart"));
                } else if (!o.ready()) {
                    boolean stands = plugin.mailboxes().list().stream().anyMatch(b -> b.key().equals(o.box()) && b.owner().equals(e.getKey()));
                    book.change(e.getKey(), stands ? r -> r.minus(o.id())
                            : r -> r.withOwed(r.owed().stream().map(x -> x.id().equals(o.id()) ? x.confirmed() : x).toList()).tell("base-news-mailbox"));
                }
        plugin.testHooks().log("SMPBASE", Map.of("event", "loaded", "kept", n[0], "undone", n[1], "held", n[2]));
    }

    private void write(Map<UUID, Rec> all) throws IOException {
        land = null;
        if (broken) throw new IOException("bases.yml is broken");
        if (diskFails) throw new IOException("test: disk full");
        Set<String> now = new java.util.HashSet<>();
        for (Rec r : all.values()) {
            spotsOf(r).forEach(s -> now.add(s.key()));
            if (r.journal() != null) spotsOf(r.journal().before()).forEach(s -> now.add(s.key()));
        }
        Set<String> g = new LinkedHashSet<>(gone);
        for (String k : written) if (!now.contains(k)) g.add(k);
        g.removeAll(now);
        YamlConfiguration y = toYaml(all, g);
        rest.forEach(y::set);
        SafeYaml.save(y, file);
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
            base(c.createSection("base"), r.base());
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
        l.addAll(r.kept().owed());
        if (!l.isEmpty()) c.set("owed", l);
        if (r.noBaseUntil() != 0) c.set("no-base-until", r.noBaseUntil());
        BaseShield s = r.shield();
        if (!s.equals(BaseShield.NONE)) {
            ConfigurationSection h = c.createSection("shield");
            h.set("jam-until", s.jamUntil());
            h.set("jam-from", s.jamFrom());
            h.set("free", s.free());
            h.set("rest-until", s.restUntil());
            s.raided().forEach((u, t) -> h.set("raided." + u, t));
            if (s.ruin() != null) base(h.createSection("ruin"), s.ruin());
        }
        if (!r.alarm().equals(Alarm.NONE)) alarm(c.createSection("alarm"), r.alarm());
        Turrets t = r.turrets();
        if (!t.equals(Turrets.NONE)) {
            ConfigurationSection h = c.createSection("turrets");
            h.set("on", t.on());
            h.set("strangers", t.strangers());
            h.set("all", t.all().stream().map(o -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("world", o.world());
                m.put("x", o.x());
                m.put("y", o.y());
                m.put("z", o.z());
                m.put("rounds", o.rounds());
                return m;
            }).toList());
        }
        if (!r.news().isEmpty()) c.set("news", r.news());
        BaseKept k = r.kept();
        k.record().forEach(c::set);
        k.base().forEach((n, v) -> c.set("base." + n, v));
        k.shield().forEach((n, v) -> c.set("shield." + n, v));
        k.alarm().forEach((n, v) -> c.set("alarm." + n, v));
    }

    private static void base(ConfigurationSection s, Base b) {
        s.set("world", b.world());
        s.set("x", b.x());
        s.set("y", b.y());
        s.set("z", b.z());
        s.set("level", b.level());
        s.set("since", b.since());
    }

    private static Base base(ConfigurationSection b) {
        return b == null ? null : new Base(java.util.Objects.requireNonNull(b.getString("world")), b.getInt("x"), b.getInt("y"), b.getInt("z"), b.getInt("level"), b.getLong("since"));
    }

    private static void alarm(ConfigurationSection s, Alarm a) {
        if (a.up()) {
            s.set("world", a.world());
            s.set("x", a.x());
            s.set("y", a.y());
            s.set("z", a.z());
        }
        s.set("on", a.on());
        s.set("dm", a.dm().name());
        if (!a.friends().isEmpty()) s.set("friends", a.friends().stream().map(UUID::toString).sorted().toList());
        if (a.missed() > 0) {
            s.set("missed", a.missed());
            s.set("missed-at", a.missedAt());
        }
        if (a.closed()) s.set("closed", true);
    }

    private static Alarm alarm(ConfigurationSection s) {
        if (s == null) return Alarm.NONE;
        String w = s.getString("world");
        return new Alarm(w != null, w == null ? "" : w, s.getInt("x"), s.getInt("y"), s.getInt("z"), s.getBoolean("on", true), Alarm.Dm.valueOf(s.getString("dm", "ALWAYS")),
                new java.util.HashSet<>(s.getStringList("friends").stream().map(UUID::fromString).toList()), s.getInt("missed"), s.getLong("missed-at"), s.getBoolean("closed"));
    }

    private static Turrets turrets(ConfigurationSection h) {
        if (h == null) return Turrets.NONE;
        List<Turrets.One> l = new ArrayList<>();
        for (Map<?, ?> m : h.getMapList("all"))
            l.add(new Turrets.One(String.valueOf(m.get("world")), ((Number) m.get("x")).intValue(), ((Number) m.get("y")).intValue(), ((Number) m.get("z")).intValue(), ((Number) m.get("rounds")).intValue()));
        return new Turrets(h.getBoolean("on", true), h.getBoolean("strangers"), l);
    }

    private static BaseShield shield(ConfigurationSection h) {
        if (h == null) return BaseShield.NONE;
        Map<UUID, Long> raided = new HashMap<>();
        ConfigurationSection l = h.getConfigurationSection("raided");
        if (l != null) for (String k : l.getKeys(false)) raided.put(UUID.fromString(k), l.getLong(k));
        return new BaseShield(h.getLong("jam-until"), h.getLong("jam-from"), h.getBoolean("free"), h.getLong("rest-until"), raided, base(h.getConfigurationSection("ruin")));
    }

    static void fromYaml(YamlConfiguration y, Map<UUID, Rec> recs, Set<String> gone) {
        gone.addAll(y.getStringList("gone"));
        ConfigurationSection s = y.getConfigurationSection("players");
        if (s != null) for (String k : s.getKeys(false)) {
            ConfigurationSection c = s.getConfigurationSection(k), j = c.getConfigurationSection("journal");
            Rec r = rec(c);
            if (j != null) r = new Rec(r.name(), r.base(), r.owed(), r.noBaseUntil(), r.news(), r.shield(), r.alarm(), r.turrets(), r.kept(),
                    new Journal(j.getLong("pseq"), rec(j.getConfigurationSection("before")), j.getString("op", "")));
            recs.put(UUID.fromString(k), r);
        }
    }

    private static Rec rec(ConfigurationSection c) {
        List<Owed> owed = new ArrayList<>();
        List<Map<String, Object>> later = new ArrayList<>();
        for (Map<?, ?> m : c.getMapList("owed")) {
            if (newer(m)) { later.add(copy(m)); continue; }
            String box = String.valueOf(m.get("box"));
            owed.add(new Owed(String.valueOf(m.get("id")), Kind.valueOf(String.valueOf(m.get("kind"))), ((Number) m.get("level")).intValue(),
                    box.isEmpty() ? null : box, Boolean.TRUE.equals(m.get("ready"))));
        }
        Base b = base(c.getConfigurationSection("base"));
        BaseKept k = new BaseKept(others(c, RECORD), others(c.getConfigurationSection("base"), BASE),
                others(c.getConfigurationSection("shield"), SHIELD), others(c.getConfigurationSection("alarm"), ALARM), later);
        return new Rec(c.getString("name", ""), b, owed, c.getLong("no-base-until"), c.getStringList("news"),
                shield(c.getConfigurationSection("shield")), alarm(c.getConfigurationSection("alarm")), turrets(c.getConfigurationSection("turrets")), k.size() == 0 ? BaseKept.NONE : k, null);
    }

    // What this version writes. Anything else in the file is a newer version's (BaseKept): add a key here when you add one above.
    private static final Set<String> RECORD = Set.of("name", "base", "owed", "no-base-until", "shield", "alarm", "turrets", "news", "journal"),
            BASE = Set.of("world", "x", "y", "z", "level", "since"),
            SHIELD = Set.of("jam-until", "jam-from", "free", "rest-until", "raided", "ruin"),
            ALARM = Set.of("world", "x", "y", "z", "on", "dm", "friends", "missed", "missed-at", "closed"),
            OWED = Set.of("id", "kind", "level", "box", "ready");

    /** Something owed that a newer version wrote: in order, but of a kind (or with details) this one doesn't know. Without an
     *  id or with something that is no kind at all it is damage, and stays one. */
    private static boolean newer(Map<?, ?> m) {
        if (!(m.get("id") instanceof String id) || id.isEmpty() || !(m.get("kind") instanceof String kind) || !kind.matches("[A-Z][A-Z_]*")) {
            throw new IllegalArgumentException("owed: " + m);
        }
        return !OWED.containsAll(m.keySet()) || java.util.Arrays.stream(Kind.values()).noneMatch(k -> k.name().equals(kind));
    }

    private static Map<String, Object> others(ConfigurationSection c, Set<String> known) {
        if (c == null) return Map.of();
        Map<String, Object> m = new LinkedHashMap<>(copy(c.getValues(false)));
        m.keySet().removeAll(known);
        return m;
    }

    /** As plain maps, to be written again. */
    private static Map<String, Object> copy(Map<?, ?> from) {
        Map<String, Object> m = new LinkedHashMap<>();
        from.forEach((k, v) -> m.put(String.valueOf(k), v instanceof ConfigurationSection s ? copy(s.getValues(false)) : v));
        return m;
    }

    void shutdown() {
        border.shutdown();
        raids.shutdown();
        walls.shutdown();
        jammer.shutdown();
        alarm.shutdown();
        turrets.shutdown();
        book.flush();
        for (Rec r : book.all().values()) for (Spot s : spotsOf(r)) {
            World w = Bukkit.getWorld(s.world());
            if (w == null || !w.isChunkLoaded(s.x() >> 4, s.z() >> 4)) continue;
            ItemDisplay d = look(w, s.x(), s.y(), s.z());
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
    void crash(String at) {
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
                m.put("kept", r.kept().owed().stream().map(o -> o.get("kind")).toList());
                m.put("wait", Math.max(0, r.noBaseUntil() - now()));
                m.put("news", r.news());
                m.put("held", book.held(u));
                m.put("raid", raids.state(u));
                m.put("jam", Math.max(0, r.shield().jamUntil() - now()));
                m.put("jam-seen", jammer.visible(u));
                m.put("dug", walls.dug(u));
                m.put("alarm", alarm.state(u, r.alarm()));
                m.put("turrets", turrets.state(u));
                m.put("restoring", walls.restoring(u));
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
        t.state("base-charge", a -> { Bukkit.getPlayerExact(a.trim()).getInventory().addItem(items.charge()); return Map.of("ok", true); });
        t.state("base-charge-use", a -> {                               // `<player> <x> <y> <z>`: a click with the charge in hand (phone tests)
            String[] v = a.trim().split("\\s+");
            Player p = Bukkit.getPlayerExact(v[0]);
            raids.charge(p, p.getWorld().getBlockAt(Integer.parseInt(v[1]), Integer.parseInt(v[2]), Integer.parseInt(v[3])));
            return Map.of("raid", raids.running(baseAt(p.getLocation()).owner()));
        });
        t.state("base-break", a -> {                                    // `<player> <x y z> [<x2 y2 z2>]`: blocks they got through (the break event, really fired)
            String[] v = a.trim().split("\\s+");
            Player p = Bukkit.getPlayerExact(v[0]);
            int[] n = java.util.Arrays.stream(v).skip(1).mapToInt(Integer::parseInt).toArray();
            int o = n.length > 3 ? 3 : 0, did = 0;
            long worst = 0;
            for (int x = n[0]; x <= n[o]; x++) for (int y = n[1]; y <= n[o + 1]; y++) for (int z = n[2]; z <= n[o + 2]; z++) {
                long t0 = System.nanoTime();
                p.breakBlock(p.getWorld().getBlockAt(x, y, z));
                worst = Math.max(worst, System.nanoTime() - t0);
                if (p.getWorld().getBlockAt(x, y, z).getType().isAir()) did++;
            }
            return Map.of("gone", did, "worst-us", worst / 1000);
        });
        t.state("base-place-of-the-world", a -> {                       // `<world> <x> <z> <r>`: as if a stronghold stood there (the test worlds have none)
            String[] v = a.trim().split("\\s+");
            spots.pretend(Bukkit.getWorld(v[0]), Integer.parseInt(v[1]), Integer.parseInt(v[2]), Integer.parseInt(v[3]));
            return Map.of("ok", true);
        });
        t.state("base-probe", a -> {                                    // `<NORMAL|NETHER> <structure> <radius>`: a real world with structures, a base next to the nearest one
            if (a.trim().equals("off")) {
                for (World w : List.copyOf(Bukkit.getWorlds())) if (w.getName().startsWith("probe_")) Bukkit.unloadWorld(w, false);
                return Map.of("ok", true);
            }
            String[] v = a.trim().split("\\s+");
            World w = Bukkit.getWorld("probe_" + v[0].toLowerCase(java.util.Locale.ROOT));
            if (w == null) w = new org.bukkit.WorldCreator("probe_" + v[0].toLowerCase(java.util.Locale.ROOT)).environment(World.Environment.valueOf(v[0]))
                    .seed(7).generateStructures(true).createWorld();
            var hit = w.locateNearestStructure(new Location(w, 0, 64, 0), org.bukkit.Registry.STRUCTURE.getOrThrow(NamespacedKey.minecraft(v[1])), 100, false);
            if (hit == null) return Map.of("found", false);
            Location at = hit.getLocation();
            spots.check(new UUID(7, 7), w, new BaseRules.Area(w.getName(), at.getBlockX(), at.getBlockZ(), Integer.parseInt(v[2])), no -> { });
            return Map.of("found", true, "x", at.getBlockX(), "z", at.getBlockZ());
        });
        t.state("base-tip", a -> {                                      // `<player>`: a one-time tip is on their action bar right now
            Player p = Bukkit.getPlayerExact(a.trim());
            plugin.hints().offer(p, "doors");
            return Map.of("holds", plugin.hints().holdsActionBar(p));
        });
        t.state("base-ticks", a -> {                                    // the longest tick since the last call (ms), and how many
            double most = 0;
            for (long n : Bukkit.getTickTimes()) most = Math.max(most, n / 1e6);
            return Map.of("worst", most, "average", Bukkit.getAverageTickTime());
        });
        t.state("base-many", a -> {                                     // `<n>`: n more bases far away, with nobody in them (what does it cost)
            String w = Bukkit.getWorlds().get(0).getName();
            for (int i = 0; i < Integer.parseInt(a.trim()); i++) {
                Base b = new Base(w, 20_000 + i * 300, -60, 20_000, 2, now());
                String name = "many_" + i;
                book.change(new UUID(77, i), r -> r.withName(name).withBase(b));
            }
            return Map.of("bases", book.all().size());
        });
        t.state("base-cost", a -> {                                     // `<world> <x> <y> <z>`: ns per event there, everybody's listeners together
            String[] v = a.trim().split("\\s+");
            Block b = Bukkit.getWorld(v[0]).getBlockAt(Integer.parseInt(v[1]), Integer.parseInt(v[2]), Integer.parseInt(v[3])), to = b.getRelative(1, 0, 0);
            var pm = Bukkit.getPluginManager();
            Map<String, java.util.function.Supplier<org.bukkit.event.Event>> all = new LinkedHashMap<>();
            all.put("flow", () -> new org.bukkit.event.block.BlockFromToEvent(b, to));
            all.put("piston", () -> new org.bukkit.event.block.BlockPistonExtendEvent(b, List.of(to, to.getRelative(1, 0, 0)), org.bukkit.block.BlockFace.EAST));
            Map<String, Object> out = new LinkedHashMap<>();
            all.forEach((k, make) -> {
                long best = Long.MAX_VALUE;
                for (int round = 0; round < 15; round++) {
                    long t0 = System.nanoTime();
                    for (int i = 0; i < 4000; i++) pm.callEvent(make.get());
                    best = Math.min(best, (System.nanoTime() - t0) / 4000);
                }
                out.put(k, best);
            });
            return out;
        });
        t.state("base-drop", a -> {                                     // `<player> <x> <y> <z>`: what they hold lies there
            String[] v = a.trim().split("\\s+");
            Player p = Bukkit.getPlayerExact(v[0]);
            ItemStack s = p.getInventory().getItem(0);
            p.getInventory().setItem(0, null);
            p.getWorld().dropItem(new Location(p.getWorld(), Integer.parseInt(v[1]) + 0.5, Integer.parseInt(v[2]), Integer.parseInt(v[3]) + 0.5), s, i -> i.setPickupDelay(200));
            return Map.of("ok", true);
        });
        t.state("base-crafts-to", a -> {                                // `<9 materials, "-" = empty>`: what a crafting table makes of them, everybody's recipes counted
            ItemStack[] grid = java.util.Arrays.stream(a.trim().split("\\s+")).map(m -> m.equals("-") ? null : new ItemStack(Material.valueOf(m))).toArray(ItemStack[]::new);
            return Map.of("recipe", Bukkit.getCraftingRecipe(grid, Bukkit.getWorlds().getFirst()) instanceof org.bukkit.Keyed k ? k.getKey().toString() : "none");
        });
        t.state("base-craft", a -> {                                    // `<player> <recipe>`: the event of taking it out of a crafting table
            String[] v = a.trim().split("\\s+");
            Player p = Bukkit.getPlayerExact(v[0]);
            var r = Bukkit.getRecipe(new NamespacedKey("smp", v[1]));
            Bukkit.getPluginManager().callEvent(new CraftItemEvent(r, p.getOpenInventory(), org.bukkit.event.inventory.InventoryType.SlotType.RESULT, 0,
                    org.bukkit.event.inventory.ClickType.LEFT, org.bukkit.event.inventory.InventoryAction.PICKUP_ALL));
            return Map.of("result", r.getResult().getType().name());
        });
        t.state("base-inputs", a -> {                                   // `{"name": "touch"}`: what the gateway tells us live (it doesn't run in these tests)
            plugin.inputs().update(com.google.gson.JsonParser.parseString(a).getAsJsonObject());
            return Map.of("ok", true);
        });
        t.state("base-jammer", a -> {                                   // `<player> <tier>`
            String[] v = a.trim().split("\\s+");
            Bukkit.getPlayerExact(v[0]).getInventory().addItem(items.jammer(Integer.parseInt(v[1])));
            return Map.of("ok", true);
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
        t.state("base-grow", a -> {                                     // the menu's way: the bigger land is looked at first
            Player p = Bukkit.getPlayerExact(a.trim());
            grow(p, baseOf(p.getUniqueId()).level());
            return Map.of("ok", true);
        });
        t.state("base-down", a -> Map.of("ok", takeDown(Bukkit.getPlayerExact(a.trim()))));
        t.state("base-fall", a -> Map.of("ok", fall(Bukkit.getPlayerExact(a.trim()).getUniqueId(), null, null)));   // a raid is through
        t.state("base-strangers", a -> Map.of("list", strangers(Bukkit.getPlayerExact(a.trim()))));
        t.state("base-back", a -> {                                     // `<owner> shop|mailbox <id>`
            String[] v = a.trim().split("\\s+");
            Player p = Bukkit.getPlayerExact(v[0]);
            return Map.of("ok", v[1].equals("shop") ? sendShopBack(p, v[2]) : sendMailboxBack(p, v[2]));
        });
        t.state("base-hint", a -> { hintNearBed(Bukkit.getPlayerExact(a.trim())); return Map.of("ok", true); });
        t.state("base-at", a -> {
            String[] v = a.trim().split("\\s+");
            Found f = at(Bukkit.getWorld(v[0]), Integer.parseInt(v[1]), Integer.parseInt(v[2]));
            return Map.of("owner", f == null ? "" : book.get(f.owner()).name());
        });
        t.reset("bases", () -> {
            for (UUID u : List.copyOf(book.all().keySet())) {
                Base b = baseOf(u);
                Alarm a = book.get(u).alarm();
                List<Turrets.One> guns = book.get(u).turrets().all();
                if (!book.change(u, r -> Rec.NONE)) continue;
                guns.forEach(this::clear);
                if (b != null) clear(b);
                if (a.up()) clear(a);
            }
            saveFails.clear();
            diskFails = false;
            crashAt = null;
            beds.clear();
            raids.reset();
            walls.reset();
            spots.forget();
            looking.clear();
            border.hideAll();
            alarm.reset();
            turrets.reset();
        });
    }
}
