package fun.cuzzilla.smp.polish;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import fun.cuzzilla.smp.polish.core.ShopItems;
import fun.cuzzilla.smp.polish.core.ShopItems.Stack;
import fun.cuzzilla.smp.polish.core.ShopRules;
import fun.cuzzilla.smp.polish.core.ShopState;
import fun.cuzzilla.smp.polish.core.ShopTxn;
import fun.cuzzilla.smp.polish.core.TestPlotRules;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.event.entity.ItemTransportingEntityValidateTargetEvent;
import io.papermc.paper.event.player.PlayerPickBlockEvent;
import io.papermc.paper.event.player.PlayerPickEntityEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.Container;
import org.bukkit.block.Dropper;
import org.bukkit.block.Hopper;
import org.bukkit.block.TileState;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.WorldSaveEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.RecipeChoice;
import org.bukkit.inventory.ShapelessRecipe;
import org.bukkit.persistence.PersistentDataType;

import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Level;

import static com.mojang.brigadier.Command.SINGLE_SUCCESS;

/**
 * Chest shops, the core (worker A; docs/CHEST-SHOPS-PLAN.md): the Bukkit side of core/ShopTxn. The registry and the
 * files (ShopFiles), the player port (stamp in the player's PDC, save + read-back from the saved file), recovery at
 * enable (before any join), the freeze (backups, failures), protection of the bodies, the hopper feed, the Shop Sign,
 * the console commands and the test hooks. {@link #run} is the only path that moves items between a shop and a player.
 * <p>
 * The body (a chest or barrel) is always empty: stock and till live in the shop's file. A body is identified by its
 * position AND its PDC shop id, never by the PDC alone.
 */
final class Shops implements ShopsApi, Listener {
    static final NamespacedKey PSEQ = new NamespacedKey("smp", "shop-pseq");
    static final NamespacedKey BODY = new NamespacedKey("smp", "shop-id");
    static final NamespacedKey PLACER = new NamespacedKey("smp", "placer");
    static final NamespacedKey SIGN_TAG = new NamespacedKey("smp", "shop-sign");
    static final NamespacedKey RECIPE = new NamespacedKey("smp", "shop_sign");

    private final SmpPolish plugin;
    private final ShopFiles files;
    private final ShopTxn txn;
    private final List<Consumer<ShopChange>> listeners = new ArrayList<>();
    private Opener opener = (p, s) -> {};
    private SetupStarter starter = (p, b) -> {};
    private final Map<String, String> byBody = new HashMap<>();          // "world:x:y:z" -> shop id (not ended)
    private final Map<String, Map<String, Long>> feedQueue = new LinkedHashMap<>();   // shop -> source -> pushes this tick
    private final File levelFolder;
    private long freezeLeaseUntil;                                       // a backup freeze thaws itself after this (ms)
    private final Set<String> saveFails = new HashSet<>();               // test hook: the next save of these is skipped
    private long sweptMarkers;                                           // display copies the sweep deleted (H-23/H-36)
    private BufferedWriter ledgerOut;
    private final Map<UUID, Long> justPlaced = new HashMap<>();
    private final Map<String, Material> templateMaterials = new HashMap<>();
    private final Set<String> orphansSeen = new HashSet<>();            // bodies without a shop, alerted once each
    private final Set<String> retired = new HashSet<>();                // ids of deleted tombstones (index.yml "retired")
    private final Map<String, Object[]> viewCache = new HashMap<>();    // id -> {state, frozen, strays, view} (#4)
    private final Map<UUID, long[]> opens = new HashMap<>();            // per-player shop opens: {window start ms, n} (#4)

    Shops(SmpPolish plugin) {
        this.plugin = plugin;
        this.files = new ShopFiles(new File(plugin.getDataFolder(), "shops"), plugin.getLogger());
        // the same item is the same item whoever holds it: 1.8 combat's per-holder sword patch is not part of identity
        ShopFiles.canonical = it -> CarItemNames.fresh(plugin.combat() == null ? it : plugin.combat().canonical(it));   // (a car item too, whichever name it was made under)
        ShopTxn.Config cfg = new ShopTxn.Config(
                Math.max(1, Math.min(ShopFiles.STACKS_CAP, cfgInt("stacks-cap", 9))), cfgInt("per-tick", 20), cfgInt("per-second", 8),
                cfgInt("feed-cap", 256), cfgInt("feed-window-seconds", 300) * 1000L, cfgInt("max-stack-kb", 64) * 1024,
                cfgInt("max-shop-kb", 512) * 1024L, cfgInt("per-player", 10));
        levelFolder = Bukkit.getWorlds().isEmpty() ? plugin.getDataFolder() : levelOf(Bukkit.getWorlds().get(0).getWorldFolder());
        String realm;
        try {
            realm = ShopFiles.realm(levelFolder);
        } catch (IOException e) {
            realm = "unknown";
        }
        txn = new ShopTxn(cfg, files, realm, () -> plugin.clock().millis(), new SecureRandom(), new ShopTxn.Events() {
            @Override public void committed(ShopTxn.Op op, UUID player, ShopState before, ShopState after, long n) {
                afterCommit(op, player, after, n);
            }
            @Override public void frozen(String reason) {
                fire(new ShopChange("*", ChangeType.FROZEN, null, null, null, 0));
                plugin.testHooks().log("SMPSHOP", Map.of("event", "frozen", "reason", reason));
            }
            @Override public void alert(String text) { Shops.this.alert(text); }
            @Override public void ledger(String line) { Shops.this.ledger(line); }
            @Override public void changed(ShopState after) { reindex(after); }
        });
        // (by name: a test plot world that isn't loaded, e.g. testnether before it is created, is still the plot)
        txn.groups(w -> plugin.settings().testPlotWorlds().contains(w) || TestPlotRules.NETHER.equals(w) ? "plot" : "season");
        if (!on()) txn.freeze("disabled");
        if (Bukkit.spigot().getSpigotConfig().getBoolean("players.disable-saving")) {
            txn.freeze("player-data-saving-off");
            alert("shops never run: spigot.yml players.disable-saving is on (the save read-back can't work)");
        }
        if (realm.equals("unknown")) txn.freeze("no-realm");
        // arriving items: also 2x the autosave interval of time (red team 12-24 #3; 5 min autosave -> 10 min)
        txn.arrivingMinMs(cfgInt("arriving-min-seconds", 600) * 1000L);
        loadAndRecover();
        recipe();
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 1, 1);
        Bukkit.getScheduler().runTaskTimer(plugin, this::verifyBodies, 1200, 1200);
        hooks();
    }

    /** The level folder (level.dat, players/data): 26.x keeps each dimension under <level>/dimensions/<ns>/<name>, so
     *  the main world's own folder is a few levels below it. */
    static File levelOf(File worldFolder) {
        File abs = worldFolder.getAbsoluteFile();
        for (File f = abs; f != null; f = f.getParentFile())          // (a fresh world has no level.dat yet at enable)
            if (f.getName().equals("dimensions") && f.getParentFile() != null) return f.getParentFile();
        for (File f = abs; f != null; f = f.getParentFile())
            if (new File(f, "level.dat").isFile()) return f;
        return abs;
    }

    private int cfgInt(String k, int def) {
        int v = plugin.settings().merged().getInt("shops." + k, def);
        return v <= 0 ? def : v;
    }

    private boolean on() {
        return plugin.settings().on("shops.enabled");
    }

    private double reach() {
        double r = plugin.settings().merged().getDouble("shops.reach", 6);
        return r <= 0 ? 6 : r;
    }

    // ------------------------------------------------------------------ load + recovery (before any join)
    private void loadAndRecover() {
        int temps = files.sweepTemps();
        ShopFiles.Loaded l = files.loadAll();
        for (ShopState s : l.shops()) txn.load(s);
        for (var e : l.broken().entrySet()) {
            ShopState ph = placeholder(e.getKey(), l.index().get(e.getKey()));
            if (ph != null) txn.load(ph);
            txn.freezeShop(e.getKey(), "closed for repairs: " + e.getValue());
        }
        retired.addAll(l.retired());
        ShopTxn.Report r = txn.recover(recoveryEnv());
        for (ShopState s : txn.shops()) reindex(s);
        writeIndex();
        plugin.getLogger().info("shops: " + txn.shops().size() + " file(s), recovery " + r + (temps > 0 ? ", " + temps + " temp file(s) dropped" : "")
                + ", realm " + txn.realm());
        plugin.testHooks().log("SMPSHOP", Map.of("event", "recovered", "confirmed", r.confirmed(), "restored", r.restored(),
                "frozen", r.frozen(), "tombstones", r.tombstonesDeleted(), "arrivingDropped", r.arrivingDropped(),
                "online", Bukkit.getOnlinePlayers().size()));
    }

    private ShopTxn.Recovery recoveryEnv() {
        File pd = ShopFiles.playerData(levelFolder);
        return new ShopTxn.Recovery() {
            @Override public long savedPseq(UUID player) { return ShopFiles.savedPseq(pd, player); }
            @Override public boolean playerDataExists() { return pd.isDirectory(); }
            @Override public boolean worldLoaded(String world) { return Bukkit.getWorld(world) != null; }
            @Override public boolean beforeDelete(String id) {         // red team 12-24 #7: off the index (retired) first
                retired.add(id);
                return writeIndex(id);
            }
        };
    }

    /** A world loaded after enable (testnether): the shops frozen only because it wasn't loaded are decided now. */
    @EventHandler
    void onWorldLoad(org.bukkit.event.world.WorldLoadEvent e) {
        ShopTxn.Report r = txn.recoverWorld(e.getWorld().getName(), recoveryEnv());
        if (r.equals(new ShopTxn.Report(0, 0, 0, 0, 0))) return;
        plugin.getLogger().info("shops: world " + e.getWorld().getName() + " loaded, recovery " + r);
        plugin.testHooks().log("SMPSHOP", Map.of("event", "recovered-world", "world", e.getWorld().getName(), "confirmed", r.confirmed(),
                "restored", r.restored(), "frozen", r.frozen(), "arrivingDropped", r.arrivingDropped()));
        for (ShopState s : List.copyOf(txn.shops())) {
            if (!e.getWorld().getName().equals(s.world)) continue;
            reindex(s);
            if (!s.ended && s.owner != null) fire(new ShopChange(s.id, ChangeType.COMMITTED, view(s), null, null, 0));
        }
        writeIndex();
    }

    /** A shop whose file can't be read: only what the index says (so its body stays protected and says "closed"). */
    private static ShopState placeholder(String id, String body) {
        if (body == null) return null;
        String[] p = body.split(":");
        if (p.length != 4) return null;
        ShopState s = new ShopState();
        s.id = id;
        s.world = p[0];
        try {
            s.x = Integer.parseInt(p[1]); s.y = Integer.parseInt(p[2]); s.z = Integer.parseInt(p[3]);
        } catch (NumberFormatException e) {
            return null;
        }
        s.kind = ShopState.Kind.SELL;
        s.bodyType = "CHEST";
        return s;
    }

    private void reindex(ShopState s) {
        byBody.values().remove(s.id);
        // a lost shop's position is no body any more (whatever stands there now is an ordinary block)
        if (s.ended || s.lost || s.world == null) return;
        String had = byBody.get(s.key());
        ShopState other = had == null ? null : txn.get(had);
        // red team 12-24 #7: a placeholder (unreadable file, owner unknown) never takes a live shop's position
        if (s.owner == null && other != null && other.owner != null && !other.ended && !other.lost) return;
        byBody.put(s.key(), s.id);
    }

    private void writeIndex() {
        writeIndex(null);
    }

    /** index.yml: every shop file's id -> body (minus {@code without}, about to be deleted), plus the retired ids. */
    private boolean writeIndex(String without) {
        Map<String, String> m = new TreeMap<>();
        for (ShopState s : txn.shops()) if (s.world != null && !s.id.equals(without)) m.put(s.id, s.key());
        try {
            files.writeIndex(m, new TreeSet<>(retired));
            return true;
        } catch (IOException e) {
            plugin.getLogger().log(Level.WARNING, "could not write shops/index.yml", e);
            return false;
        }
    }

    private void alert(String text) {
        plugin.getLogger().severe("[shops] " + text);
        plugin.relay().admin("chest shops: " + text);
        plugin.testHooks().log("SMPSHOP", Map.of("event", "alert", "text", text));
    }

    private void ledger(String line) {
        try {
            if (ledgerOut == null) ledgerOut = Files.newBufferedWriter(new File(plugin.getDataFolder(), "shops-ledger.log").toPath(),
                    StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            ledgerOut.write(line);
            ledgerOut.newLine();
            ledgerOut.flush();
        } catch (IOException e) {
            plugin.getLogger().log(Level.WARNING, "shops-ledger.log: " + e.getMessage());
        }
        plugin.testHooks().log("SMPSHOPLEDGER", Map.of("line", line));
    }

    private void fire(ShopChange c) {
        plugin.testHooks().log("SMPSHOPCHANGE", Map.of("type", c.type().name(), "shop", c.shopId()));
        for (Consumer<ShopChange> l : listeners) {
            try {
                l.accept(c);
            } catch (RuntimeException e) {
                plugin.getLogger().log(Level.SEVERE, "a shop change listener failed", e);
            }
        }
    }

    // ------------------------------------------------------------------ views
    /** Views are cached per committed state (a write replaces the ShopState object), freeze flag and strays (#4). */
    private ShopView view(ShopState s) {
        boolean fz = txn.frozen(s.id);
        int st = strays(s);
        Object[] c = viewCache.get(s.id);
        if (c != null && c[0] == s && (Boolean) c[1] == fz && (Integer) c[2] == st) return (ShopView) c[3];
        ShopView v = ShopView.of(s, ShopFiles::item, fz, st);
        viewCache.put(s.id, new Object[]{s, fz, st, v});
        return v;
    }

    /** Items that got into the body's own inventory (op commands): shown to the owner, popped out at the body. */
    private int strays(ShopState s) {
        World w = s.world == null ? null : Bukkit.getWorld(s.world);
        if (w == null || !w.isChunkLoaded(s.x >> 4, s.z >> 4)) return 0;
        Inventory inv = ContainerAccess.inventory(w.getBlockAt(s.x, s.y, s.z));
        if (inv == null) return 0;
        int n = 0;
        for (ItemStack it : inv.getContents()) if (it != null && !it.isEmpty()) n += it.getAmount();
        return n;
    }

    private static String key(Block b) {
        return b.getWorld().getName() + ":" + b.getX() + ":" + b.getY() + ":" + b.getZ();
    }

    /** The registered shop of this position (frozen too), checking only the registry. */
    private ShopState registered(Block b) {
        String id = byBody.get(key(b));
        return id == null ? null : txn.get(id);
    }

    /** This player's shop, by the registry: one from before {@link BaseSpots#BY} has no mark of its placer that a base would know. */
    boolean owns(Player p, Block b) {
        ShopState s = registered(b);
        return s != null && p.getUniqueId().equals(s.owner);
    }

    private static String bodyId(Block b) {
        return b.getState(false) instanceof TileState t ? t.getPersistentDataContainer().get(BODY, PersistentDataType.STRING) : null;
    }

    /** Position + body type + body PDC id: the live body of a live shop. */
    private boolean bodyOk(ShopState s) {
        if (s == null || s.ended || s.lost || s.world == null) return false;
        World w = Bukkit.getWorld(s.world);
        if (w == null || !w.isChunkLoaded(s.x >> 4, s.z >> 4)) return false;
        Block b = w.getBlockAt(s.x, s.y, s.z);
        return b.getType().name().equals(s.bodyType) && s.id.equals(bodyId(b));
    }

    @Override public ShopView at(Block b) {
        ShopState s = b == null ? null : registered(b);
        return s != null && s.owner != null && bodyOk(s) ? view(s) : null;
    }

    @Override public boolean isBody(Block b) {
        return b != null && registered(b) != null;
    }

    @Override public ShopView view(String id) {
        ShopState s = id == null ? null : txn.get(id);
        return s == null || s.ended || s.owner == null ? null : view(s);
    }

    @Override public List<ShopView> all() {
        List<ShopView> l = new ArrayList<>();
        for (ShopState s : txn.shops()) if (!s.ended && s.owner != null) l.add(view(s));
        return l;
    }

    @Override public List<ShopView> of(UUID owner) {
        List<ShopView> l = new ArrayList<>();
        for (ShopState s : txn.shops()) if (!s.ended && owner.equals(s.owner)) l.add(view(s));
        return l;
    }

    @Override public List<ShopView> untold(UUID owner) {
        List<ShopView> l = new ArrayList<>();
        for (ShopState s : txn.shops()) if (s.tellOwner && owner.equals(s.owner) && txn.canTell(s.id)) l.add(view(s));
        return l;
    }

    @Override public void told(String id) { txn.told(id); }

    @Override public long issueNonce(Player p, String shopId) { return txn.issueNonce(p.getUniqueId(), shopId); }
    @Override public void onChange(Consumer<ShopChange> l) { listeners.add(l); }
    @Override public void setOpener(Opener o) { opener = o; }
    @Override public void setSetupStarter(SetupStarter s) { starter = s; }

    @Override public long maxFor(Player p, ShopView shop) {
        ShopState s = shop == null ? null : txn.get(shop.id());
        return s == null ? 0 : ShopRules.maxFor(s, new Port(p).storage());
    }

    // ------------------------------------------------------------------ the player port
    /** A live player as the transaction sees them (36 storage slots, the stamp, save + read-back). */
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
            if (slot < 0 || slot >= 36) throw new IllegalArgumentException("slot " + slot);
            p.getInventory().setItem(slot, s == null ? null : ShopFiles.item(s));
            if (s != null && plugin.combat() != null) plugin.combat().rescan(p);   // its per-holder patch, next tick
        }
        @Override public long pseq() {
            Long v = p.getPersistentDataContainer().get(PSEQ, PersistentDataType.LONG);
            return v == null ? 0 : v;
        }
        @Override public void setPseq(long v) { p.getPersistentDataContainer().set(PSEQ, PersistentDataType.LONG, v); }
        @Override public void save() {
            if (saveFails.remove(p.getName())) {
                plugin.getLogger().warning("TEST: skipping the save of " + p.getName() + " (shop-savefail)");
                return;
            }
            p.saveData();
        }
        @Override public long savedPseq() { return ShopFiles.savedPseq(ShopFiles.playerData(levelFolder), p.getUniqueId()); }
    }

    // ------------------------------------------------------------------ step 0 facts + run
    private ShopTxn.Facts facts(Player p, ShopState s, Kind k) {
        boolean same = true, reach = true, body = true;
        if (s != null && k != Kind.COLLECT_LOST && k != Kind.SETTINGS && s.world != null) {
            World w = Bukkit.getWorld(s.world);
            same = w != null && w.equals(p.getWorld());
            reach = same && p.getEyeLocation().distance(new Location(w, s.x + 0.5, s.y + 0.5, s.z + 0.5)) <= reach();
            body = bodyOk(s);
        }
        GameMode gm = p.getGameMode();
        return new ShopTxn.Facts(p.isOnline(), !p.isDead(), same, reach, gm == GameMode.SURVIVAL || gm == GameMode.ADVENTURE,
                otherScreen(p), pending(p), p.getItemOnCursor().isEmpty(), body);
    }

    /** Another screen is open (not one of ours): a trade, a vault, a chest, a crafting table, or items left in the 2×2
     *  grid of the player's own inventory (they'd come back later and maybe drop). */
    private static boolean otherScreen(Player p) {
        Inventory top = p.getOpenInventory().getTopInventory();
        if (top.getHolder(false) instanceof ShopScreen) return false;
        if (top.getType() == InventoryType.CRAFTING) {
            for (int i = 1; i < Math.min(5, top.getSize()); i++) {
                ItemStack it = top.getItem(i);
                if (it != null && !it.isEmpty()) return true;
            }
            return false;
        }
        return true;
    }

    /** A vault, mailbox or grave write for this player that hasn't landed yet (they save on their own timers). */
    private boolean pending(Player p) {
        UUID u = p.getUniqueId();
        return (plugin.vault() != null && plugin.vault().pendingFor(u))
                || (plugin.mailboxes() != null && plugin.mailboxes().pendingFor(u))
                || (plugin.graves() != null && plugin.graves().pendingFor(u));
    }

    @Override
    public Result run(Player p, Request r) {
        try {
            return runInner(p, r);
        } catch (ShopTxn.Crash c) {
            throw c;
        } catch (RuntimeException e) {
            plugin.getLogger().log(Level.SEVERE, "shop request failed", e);
            return Result.refused(ShopTxn.ERROR);
        }
    }

    private Result runInner(Player p, Request r) {
        if (p == null || r == null || r.kind() == null || !Bukkit.isPrimaryThread()) return Result.refused(ShopTxn.ERROR);
        if (r.kind() == Kind.POP_STRAYS) return popStrays(p, r);
        ShopState s = r.kind() == Kind.SETUP ? null : txn.get(r.shopId());
        ShopTxn.Req q;
        Block setupBody = null;
        if (r.kind() == Kind.SETUP) {
            SetupSpec su = r.setup();
            if (su == null || su.body() == null || su.kind() == null) return Result.refused(ShopRules.BAD_TERMS);
            Result can = canSetUp(p, su.body());
            if (!can.ok()) return can;
            Stack sell, pay;
            try {
                sell = su.sellTemplate() == null ? null : template(su.sellTemplate());
                pay = su.payTemplate() == null ? null : template(su.payTemplate());
            } catch (RuntimeException e) {
                return Result.refused(ShopRules.BAD_TERMS);
            }
            setupBody = su.body();
            Block b = setupBody;
            q = new ShopTxn.Req(ShopTxn.Op.SETUP, null, r.nonce(), 0, null, 0, 0, 0, -1, -1, false,
                    new ShopTxn.Setup(b.getWorld().getName(), b.getX(), b.getY(), b.getZ(), b.getType().name(),
                            ShopState.Kind.valueOf(su.kind().name()), sell, pay, su.amount(), su.price(), su.showLocation(),
                            signKind(p), p.getName()), null);
        } else if (r.kind() == Kind.SETTINGS) {
            SettingsSpec st = r.settings();
            if (st == null) return Result.refused(ShopTxn.ERROR);
            Stack lp;
            try {
                lp = st.listingPayTemplate() == null ? null : template(st.listingPayTemplate());
            } catch (RuntimeException e) {
                return Result.refused(ShopRules.BAD_TERMS);
            }
            q = new ShopTxn.Req(ShopTxn.Op.SETTINGS, r.shopId(), r.nonce(), 0, null, 0, 0, 0, -1, -1, false, null,
                    new ShopTxn.Settings(st.amount(), st.price(), st.listed(), st.paused(), st.showLocation(), st.listingId(), lp, st.listingPrice()));
        } else {
            q = new ShopTxn.Req(ShopTxn.Op.valueOf(r.kind().name()), r.shopId(), r.nonce(), r.termsRev(), r.listingId(),
                    r.listingRev(), r.listingPrice(), r.want(), r.playerSlot(), r.shopSlot(), r.half(), null, null);
        }
        ShopTxn.Facts f = facts(p, s, r.kind());
        ShopTxn.Outcome o = txn.run(new Port(p), f, q);
        if (!o.ok() && o.key().equals(ShopTxn.TAP_AGAIN)) p.closeInventory();
        if (o.ok() && setupBody != null) stampBody(setupBody, o.after().id);
        if (o.ok() && r.kind() == Kind.SETTINGS) {      // red team 12-24 #5: markers, maps, displays, menus (privacy: at once)
            reindex(o.after());
            fire(new ShopChange(o.after().id, ChangeType.SETTINGS, view(o.after()), p.getUniqueId(), Kind.SETTINGS, 0));
        }
        plugin.testHooks().log("SMPSHOP", Map.of("event", o.ok() ? "ok" : "refused", "player", p.getName(), "kind", r.kind().name(),
                "shop", o.after() == null ? String.valueOf(r.shopId()) : o.after().id, "key", o.key(), "n", o.n()));
        ShopView after = o.after() == null || o.after().ended ? null : view(o.after());
        if (o.ok() && o.after().ended) writeIndex();
        return new Result(o.ok(), o.key(), Map.of("n", Long.toString(o.n())), o.n(), after);
    }

    /** The kind of the Shop Sign the player actually carries (the held one first). */
    private String signKind(Player p) {
        ItemStack h = p.getInventory().getItem(p.getInventory().getHeldItemSlot());
        if (isShopSign(h)) return ShopFiles.stack(h).kind();
        for (ItemStack it : p.getInventory().getStorageContents()) if (isShopSign(it)) return ShopFiles.stack(it).kind();
        return ShopFiles.stack(shopSignItem()).kind();
    }

    /** A client-chosen template: decoded, never an item, 1-count, size-capped (H-21, H-27, H-35). */
    private Stack template(byte[] b) {
        if (b.length > cfgInt("max-stack-kb", 64) * 1024) throw new IllegalArgumentException("too big");
        ItemStack it = ItemStack.deserializeBytes(b);
        if (it.isEmpty() || it.getPersistentDataContainer().has(DISPLAY_MARKER)) throw new IllegalArgumentException("bad template");
        return ShopFiles.stack(it.asOne());
    }

    private void stampBody(Block b, String id) {
        if (b.getState() instanceof TileState t) {
            t.getPersistentDataContainer().set(BODY, PersistentDataType.STRING, id);
            t.update(true, false);
        }
        writeIndex();
        ShopState s = txn.get(id);
        fire(new ShopChange(id, ChangeType.CREATED, s == null ? null : view(s), s == null ? null : s.owner, Kind.SETUP, 1));
    }

    private void afterCommit(ShopTxn.Op op, UUID player, ShopState after, long n) {
        reindex(after);
        if (op == ShopTxn.Op.SETUP) return;                  // stampBody fires CREATED once the body carries the id
        if (after.ended) {
            World w = Bukkit.getWorld(after.world);
            if (w != null && w.isChunkLoaded(after.x >> 4, after.z >> 4)) {
                Block b = w.getBlockAt(after.x, after.y, after.z);
                if (b.getState() instanceof TileState t && after.id.equals(t.getPersistentDataContainer().get(BODY, PersistentDataType.STRING))) {
                    t.getPersistentDataContainer().remove(BODY);
                    t.update(true, false);
                }
            }
            fire(new ShopChange(after.id, ChangeType.ENDED, null, player, op == ShopTxn.Op.BREAK_EMPTY ? Kind.CLOSE : Kind.valueOf(op.name()), n));
            return;
        }
        fire(new ShopChange(after.id, ChangeType.COMMITTED, view(after), player, Kind.valueOf(op.name()), n));
    }

    // ------------------------------------------------------------------ setup checks
    @Override
    public Result canSetUp(Player p, Block b) {
        if (!on()) return Result.refused("shop-off");
        if (txn.frozen()) return Result.refused(ShopTxn.FROZEN);
        if (b == null || !plugin.settings().play(b.getWorld())) return Result.refused("shop-setup-world");
        if (p.getGameMode() != GameMode.SURVIVAL && p.getGameMode() != GameMode.ADVENTURE) return Result.refused(ShopTxn.MODE);
        Material m = b.getType();
        if (m != Material.CHEST && m != Material.BARREL) return Result.refused("shop-setup-kind");
        if (registered(b) != null) return Result.refused("shop-setup-already");
        if (!(b.getState(false) instanceof TileState t)) return Result.refused("shop-setup-kind");
        String placer = t.getPersistentDataContainer().get(PLACER, PersistentDataType.STRING);
        if (!p.getUniqueId().toString().equals(placer)) return Result.refused("shop-setup-not-placed");
        if (b.getBlockData() instanceof org.bukkit.block.data.type.Chest c && c.getType() != org.bukkit.block.data.type.Chest.Type.SINGLE)
            return Result.refused("shop-setup-double");
        Inventory inv = ContainerAccess.inventory(b);
        if (inv == null) return Result.refused("shop-setup-kind");
        if (plugin.bases() != null && !plugin.bases().allowed(p.getUniqueId(), b.getLocation())) return Result.refused("base-not-yours");
        for (ItemStack it : inv.getContents()) if (it != null && !it.isEmpty()) return Result.refused("shop-setup-not-empty");
        int max = cfgInt("per-player", 10);
        if (txn.ownedIn(p.getUniqueId(), b.getWorld().getName()) >= max)
            return Result.refused(ShopTxn.LIMIT, Map.of("max", Integer.toString(max)), null);
        if (!b.getWorld().equals(p.getWorld()) || p.getEyeLocation().distance(b.getLocation().add(0.5, 0.5, 0.5)) > reach())
            return Result.refused(ShopTxn.TOO_FAR);
        return Result.done(ShopTxn.DONE, 0, null);
    }

    // ------------------------------------------------------------------ the Shop Sign
    @Override
    public ItemStack shopSignItem() {
        ItemStack s = new ItemStack(Material.OAK_SIGN);
        s.editMeta(m -> {
            m.displayName(Component.text("Shop Sign", Brand.GLOW).decoration(TextDecoration.ITALIC, false));
            m.lore(List.of(
                    Component.text("right-click a chest or barrel you placed", Brand.IRON).decoration(TextDecoration.ITALIC, false),
                    Component.text("to open a shop there · /help shops", Brand.IRON).decoration(TextDecoration.ITALIC, false)));
            m.setEnchantmentGlintOverride(true);
            m.getPersistentDataContainer().set(SIGN_TAG, PersistentDataType.BYTE, (byte) 1);
        });
        return s;
    }

    @Override
    public boolean isShopSign(ItemStack s) {
        return s != null && !s.isEmpty() && s.hasItemMeta() && s.getItemMeta().getPersistentDataContainer().has(SIGN_TAG, PersistentDataType.BYTE);
    }

    private void recipe() {
        Bukkit.removeRecipe(RECIPE);
        if (!on()) return;
        ShapelessRecipe r = new ShapelessRecipe(RECIPE, shopSignItem());
        r.addIngredient(new RecipeChoice.MaterialChoice(Tag.ITEMS_SIGNS));
        r.addIngredient(Material.GOLD_INGOT);
        Bukkit.addRecipe(r);
    }

    // ------------------------------------------------------------------ ticking: caps, hopper feed, the backup lease
    private void tick() {
        txn.tick();
        // #3: save-off (backup, ops archive, anything): frozen while the main world doesn't save
        if (!Bukkit.getWorlds().isEmpty()) {
            boolean off = !Bukkit.getWorlds().get(0).isAutoSave();
            if (off && !txn.frozenReasons().contains("saves-off")) txn.freeze("saves-off");
            else if (!off && txn.frozenReasons().contains("saves-off")) {
                txn.thaw("saves-off");
                fire(new ShopChange("*", ChangeType.THAWED, null, null, null, 0));
            }
        }
        if (!feedQueue.isEmpty()) processFeed();
        if (freezeLeaseUntil > 0 && plugin.clock().millis() > freezeLeaseUntil) {
            freezeLeaseUntil = 0;
            txn.thaw("backup");
            alert("the backup freeze lease ran out without a thaw (backup container gone?): shops thawed on their own");
            fire(new ShopChange("*", ChangeType.THAWED, null, null, null, 0));
        }
    }

    // ------------------------------------------------------------------ join / quit / modes (sessions + the sweep)
    @EventHandler
    void onJoin(PlayerJoinEvent e) {
        sweep(e.getPlayer().getInventory(), e.getPlayer());
        if (on()) e.getPlayer().discoverRecipe(RECIPE);
    }

    @EventHandler
    void onQuit(PlayerQuitEvent e) {
        txn.endSession(e.getPlayer().getUniqueId());
        justPlaced.remove(e.getPlayer().getUniqueId());
        opens.remove(e.getPlayer().getUniqueId());
        saveFails.remove(e.getPlayer().getName());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onDeath(PlayerDeathEvent e) { txn.endSession(e.getEntity().getUniqueId()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onMode(PlayerGameModeChangeEvent e) {
        Player p = e.getPlayer();
        txn.endSession(p.getUniqueId());
        if (p.getOpenInventory().getTopInventory().getHolder(false) instanceof ShopScreen)
            Bukkit.getScheduler().runTask(plugin, () -> p.closeInventory());
    }

    /** Display copies (H-23/H-36): anything carrying the marker in a real inventory is deleted, loudly. */
    private void sweep(Inventory inv, Player who) {
        if (inv == null || inv.getHolder(false) instanceof ShopScreen) return;
        for (int i = 0; i < inv.getSize(); i++) {
            ItemStack it = inv.getItem(i);
            if (!marked(it)) continue;
            inv.setItem(i, null);
            sweptMarkers += it.getAmount();
            plugin.getLogger().severe("[shops] deleted a shop display copy found in " + (who == null ? String.valueOf(inv.getType()) : who.getName())
                    + "'s inventory: " + it + " " + (it.getItemMeta() == null ? "" : it.getItemMeta().getAsComponentString()));
            plugin.testHooks().log("SMPSHOP", Map.of("event", "swept", "item", it.getType().name(), "amount", it.getAmount()));
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    void onOpen(InventoryOpenEvent e) {
        if (e.getPlayer() instanceof Player p) sweep(p.getInventory(), p);
        sweep(e.getInventory(), null);
        // belt: a shop body's own screen never opens, for anyone, in any mode (H-29b)
        if (shopOf(e.getInventory()) != null) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    void onPickupMarker(EntityPickupItemEvent e) {
        ItemStack it = e.getItem().getItemStack();
        if (marked(it)) {
            e.setCancelled(true);
            sweptMarkers += it.getAmount();
            plugin.getLogger().severe("[shops] deleted a shop display copy lying on the ground: " + it);
            e.getItem().remove();
        }
    }

    /** At most 4 shop opens per player per second (plenty for a person; a macro gets nothing). */
    private boolean openAllowed(Player p) {
        long now = plugin.clock().millis();
        long[] w = opens.computeIfAbsent(p.getUniqueId(), k -> new long[]{now, 0});
        if (now - w[0] >= 1000) { w[0] = now; w[1] = 0; }
        return ++w[1] <= 4;
    }

    // ------------------------------------------------------------------ interact: deny every body screen, then B
    @EventHandler(priority = EventPriority.LOWEST)
    void onInteract(PlayerInteractEvent e) {
        Block b = e.getClickedBlock();
        if (b == null) return;
        Player p = e.getPlayer();
        ShopState s = registered(b);
        if (s != null) {
            if (e.getAction() == Action.LEFT_CLICK_BLOCK) return;      // (a denied click never starts the digging; onBreak says who may, and tells the others)
            boolean placing = e.getAction() == Action.RIGHT_CLICK_BLOCK && p.isSneaking() && e.getItem() != null
                    && e.getItem().getType().isBlock() && !isShopSign(e.getItem());
            e.setUseInteractedBlock(Event.Result.DENY);
            if (!placing) e.setUseItemInHand(Event.Result.DENY);
            if (e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getHand() != EquipmentSlot.HAND || placing) return;
            Long placed = justPlaced.get(p.getUniqueId());
            if (placed != null && plugin.clock().millis() - placed < 1500) return;
            if (txn.frozen(s.id) || s.owner == null) {
                plugin.messenger().send(p, ShopTxn.FROZEN, Messenger.Channel.ACTIONBAR);
                return;
            }
            if (s.lost || !bodyOk(s)) return;
            if (!openAllowed(p)) return;                     // #4: a click macro can't make the server build views
            opener.open(p, view(s));
            return;
        }
        String orphan = bodyId(b);
        if (orphan != null && (b.getType() == Material.CHEST || b.getType() == Material.BARREL) && txn.get(orphan) == null
                && plugin.settings().play(b.getWorld())) {
            // H-33: a body whose shop file AND index entry are gone: never an ordinary chest again by accident
            e.setUseInteractedBlock(Event.Result.DENY);
            e.setUseItemInHand(Event.Result.DENY);
            if (e.getHand() == EquipmentSlot.HAND && orphansSeen.add(key(b)))
                alert("a shop body at " + key(b) + " names shop " + orphan + " but no file or index entry has it (closed for repairs)");
            if (e.getHand() == EquipmentSlot.HAND) plugin.messenger().send(p, ShopTxn.FROZEN, Messenger.Channel.ACTIONBAR);
            return;
        }
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || !isShopSign(e.getItem())) return;
        Material m = b.getType();
        if (m != Material.CHEST && m != Material.BARREL) return;
        e.setUseInteractedBlock(Event.Result.DENY);
        e.setUseItemInHand(Event.Result.DENY);
        if (e.getHand() != EquipmentSlot.HAND) return;
        Result can = canSetUp(p, b);
        if (!can.ok()) {
            send(p, can, Messenger.Channel.ACTIONBAR);
            return;
        }
        justPlaced.put(p.getUniqueId(), plugin.clock().millis());
        starter.start(p, b);
    }

    private void send(Player p, Result r, Messenger.Channel ch) {
        List<TagResolver> v = new ArrayList<>();
        r.placeholders().forEach((k, x) -> v.add(Placeholder.unparsed(k, x)));
        plugin.messenger().send(p, r.messageKey(), ch, v.toArray(TagResolver[]::new));
    }

    @EventHandler(priority = EventPriority.LOWEST)
    void onPickBlock(PlayerPickBlockEvent e) {
        if (isBody(e.getBlock())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    void onPickEntity(PlayerPickEntityEvent e) {
        if (e.getEntity().getPersistentDataContainer().has(DISPLAY_MARKER)) e.setCancelled(true);
    }

    // ------------------------------------------------------------------ place: the placer mark, doubles, the sign
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onPlaceGuard(BlockPlaceEvent e) {
        if (isShopSign(e.getItemInHand())) {
            e.setCancelled(true);                                   // the tool isn't a sign to put up
            plugin.messenger().send(e.getPlayer(), "shop-sign-use", Messenger.Channel.ACTIONBAR);
            return;
        }
        Block b = e.getBlockPlaced();
        if (b.getBlockData() instanceof org.bukkit.block.data.type.Chest c && c.getType() != org.bukkit.block.data.type.Chest.Type.SINGLE) {
            for (BlockFace f : new BlockFace[]{BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST}) {
                if (isBody(b.getRelative(f))) {
                    e.setCancelled(true);
                    plugin.messenger().send(e.getPlayer(), "shop-place-beside", Messenger.Channel.ACTIONBAR);
                    return;
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onPlaceMark(BlockPlaceEvent e) {
        Block b = e.getBlockPlaced();
        if (b.getType() != Material.CHEST && b.getType() != Material.BARREL) return;
        if (b.getState() instanceof TileState t) {
            t.getPersistentDataContainer().set(PLACER, PersistentDataType.STRING, e.getPlayer().getUniqueId().toString());
            t.getPersistentDataContainer().remove(BODY);          // a block-entity copy (pick-block data) is never a body
            t.update(true, false);
        }
    }

    // ------------------------------------------------------------------ break + the world (H-9, H-10, H-11)
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    void onBreak(BlockBreakEvent e) {
        ShopState s = registered(e.getBlock());
        Player p = e.getPlayer();
        if (s == null) {
            String orphan = bodyId(e.getBlock());
            if (orphan != null && txn.get(orphan) == null && plugin.settings().play(e.getBlock().getWorld())) {
                e.setCancelled(true);                             // H-33: closed for repairs, not a chest to take
                plugin.messenger().send(p, ShopTxn.FROZEN, Messenger.Channel.ACTIONBAR);
            }
            return;
        }
        if (txn.shopFrozen(s.id) != null || s.owner == null) {
            e.setCancelled(true);
            plugin.messenger().send(p, ShopTxn.FROZEN, Messenger.Channel.ACTIONBAR);
            return;
        }
        if (!p.getUniqueId().equals(s.owner)) {
            e.setCancelled(true);
            plugin.messenger().send(p, "shop-break-not-yours", Messenger.Channel.ACTIONBAR, Placeholder.unparsed("owner", String.valueOf(s.ownerName)));
            return;
        }
        if (!ShopItems.empty(s.stock) || !ShopItems.empty(s.till) || !s.arriving.isEmpty()) {
            e.setCancelled(true);
            plugin.messenger().send(p, "shop-break-close-first", Messenger.Channel.ACTIONBAR);
            return;
        }
        ShopTxn.Outcome o = txn.run(new Port(p), facts(p, s, Kind.CLOSE), ShopTxn.Req.of(ShopTxn.Op.BREAK_EMPTY, s.id, 0));
        if (!o.ok()) {
            e.setCancelled(true);
            plugin.messenger().send(p, o.key(), Messenger.Channel.ACTIONBAR);
            return;
        }
        writeIndex();
        plugin.messenger().send(p, "shop-broken", Messenger.Channel.ACTIONBAR);
        plugin.testHooks().log("SMPSHOP", Map.of("event", "broken", "player", p.getName(), "shop", s.id));
    }

    boolean guarded(Block b) { return isBody(b); }

    @EventHandler(priority = EventPriority.HIGHEST) void onExplode(EntityExplodeEvent e) { e.blockList().removeIf(this::guarded); }
    @EventHandler(priority = EventPriority.HIGHEST) void onBlockExplode(BlockExplodeEvent e) { e.blockList().removeIf(this::guarded); }
    @EventHandler(priority = EventPriority.HIGHEST) void onPiston(BlockPistonExtendEvent e) {
        if (e.getBlocks().stream().anyMatch(this::guarded)) e.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.HIGHEST) void onPistonRetract(BlockPistonRetractEvent e) {
        if (e.getBlocks().stream().anyMatch(this::guarded)) e.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.HIGHEST) void onBurn(BlockBurnEvent e) { if (guarded(e.getBlock())) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST) void onEntityChange(EntityChangeBlockEvent e) { if (guarded(e.getBlock())) e.setCancelled(true); }

    /** Golems never pick a shop body as a target (no strays from golems, nothing taken out). */
    @EventHandler(priority = EventPriority.HIGHEST)
    void onGolem(ItemTransportingEntityValidateTargetEvent e) {
        if (guarded(e.getBlock())) e.setAllowed(false);
    }

    @EventHandler
    void onChunkStale(ChunkLoadEvent e) {
        stripRetired(e.getChunk());
        String w = e.getWorld().getName();
        int cx = e.getChunk().getX(), cz = e.getChunk().getZ();
        List<String> here = new ArrayList<>();
        for (ShopState s : txn.shops()) if (!s.ended && !s.lost && w.equals(s.world) && s.x >> 4 == cx && s.z >> 4 == cz) here.add(s.id);
        if (!here.isEmpty()) Bukkit.getScheduler().runTask(plugin, () -> here.forEach(this::staleCheck));
    }

    /** #6: a chest/barrel still carrying the id of an ended or deleted shop (a crash between the close and the body's
     *  update) is an ordinary container again: the stale id is removed so it never looks like a body. */
    private void stripRetired(org.bukkit.Chunk c) {
        for (BlockState st : c.getTileEntities(b -> b.getType() == Material.CHEST || b.getType() == Material.BARREL, false)) {
            if (!(st instanceof TileState t)) continue;
            String id = t.getPersistentDataContainer().get(BODY, PersistentDataType.STRING);
            if (id == null) continue;
            ShopState s = txn.get(id);
            boolean stale = retired.contains(id) || (s != null && (s.ended || s.lost))
                    || (s != null && !s.key().equals(key(st.getBlock())));
            if (!stale) continue;
            Block b = st.getBlock();
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (b.getState() instanceof TileState live && id.equals(live.getPersistentDataContainer().get(BODY, PersistentDataType.STRING))) {
                    live.getPersistentDataContainer().remove(BODY);
                    live.update(true, false);
                    plugin.testHooks().log("SMPSHOP", Map.of("event", "stale-id-stripped", "shop", id));
                }
            });
        }
    }

    private void verifyBodies() {
        for (ShopState s : List.copyOf(txn.shops())) if (!s.ended && !s.lost) staleCheck(s.id);
    }

    /** The body is gone some other way (/setblock, /fill, a wiped region): the shop turns lost, never deleted. */
    void staleCheck(String id) {
        ShopState s = txn.get(id);
        if (s == null || s.ended || s.lost || s.owner == null || txn.shopFrozen(id) != null) return;
        World w = Bukkit.getWorld(s.world);
        if (w == null || !w.isChunkLoaded(s.x >> 4, s.z >> 4)) return;
        if (bodyOk(s)) return;
        if (txn.markLost(id)) {
            byBody.values().remove(id);
            plugin.getLogger().warning("[shops] the body of shop " + id + " at " + s.key() + " is gone: the shop is lost (contents kept for its owner)");
            plugin.testHooks().log("SMPSHOP", Map.of("event", "lost", "shop", id));
            fire(new ShopChange(id, ChangeType.LOST, view(txn.get(id)), null, null, 0));
        }
    }

    private boolean evictStop;

    /** Test hook: the main thread stops here for good, and the server is killed. */
    private void stopHere(String point) {
        plugin.testHooks().log("SMPSHOPCRASH", Map.of("point", point));
        while (true) {
            try { Thread.sleep(60_000); } catch (InterruptedException ignored) { /* stay stopped */ }
        }
    }

    /**
     * The owner of the base around it sends a shop back ({@code Bases} checks whose base and whose shop): lost in one
     * write with everything in it, collected by its owner in "My shops". Its chest stays, an ordinary empty one. False:
     * nothing happened (a trade or a backup is in the middle of something).
     */
    boolean evict(String id, UUID by) {
        ShopState s = txn.get(id);
        if (s == null || s.owner == null || !txn.evict(id, by)) return false;
        byBody.values().remove(id);
        World w = Bukkit.getWorld(s.world);                    // (not loaded: stripRetired, when its chunk is)
        if (w != null && w.isChunkLoaded(s.x >> 4, s.z >> 4)) {
            Block b = w.getBlockAt(s.x, s.y, s.z);
            if (b.getState() instanceof TileState t && id.equals(t.getPersistentDataContainer().get(BODY, PersistentDataType.STRING))) {
                t.getPersistentDataContainer().remove(BODY);
                t.update(true, false);
            }
        }
        if (evictStop) {                                       // (test hook: killed before its owner hears of it)
            evictStop = false;
            stopHere("EVICT_BODY");
        }
        plugin.testHooks().log("SMPSHOP", Map.of("event", "evicted", "shop", id));
        fire(new ShopChange(id, ChangeType.LOST, view(txn.get(id)), null, null, 0));
        return true;
    }

    /** POP_STRAYS: items in the body's own inventory (only an op command can put any there) are spilled at the body.
     *  Not strictly exact across a crash: item entities live in separate entity region files, saved apart from the
     *  block (red team 12-24 #9: documented, op-only, left as it is). */
    private Result popStrays(Player p, Request r) {
        ShopState s = txn.get(r.shopId());
        if (s == null || s.ended || s.owner == null) return Result.refused(ShopTxn.GONE);
        if (!p.getUniqueId().equals(s.owner)) return Result.refused(ShopTxn.NOT_YOURS);
        ShopTxn.Facts f = facts(p, s, Kind.POP_STRAYS);
        if (!f.bodyOk()) return Result.refused(ShopTxn.GONE);
        if (!f.inReach()) return Result.refused(ShopTxn.TOO_FAR);
        if (!f.modeOk()) return Result.refused(ShopTxn.MODE);
        World w = Bukkit.getWorld(s.world);
        Block b = w.getBlockAt(s.x, s.y, s.z);
        BlockEdit ed = BlockEdit.of(b);                  // #1: the emptied body is marked changed (no copy left on disk)
        long n = 0;
        if (ed != null) {
            Location at = b.getLocation().add(0.5, 1.1, 0.5);
            List<ItemStack> out = new ArrayList<>();
            for (int i = 0; i < ed.inv.getSize(); i++) {
                ItemStack it = ed.inv.getItem(i);
                if (it == null || it.isEmpty()) continue;
                ed.inv.setItem(i, null);
                out.add(it);
            }
            if (!out.isEmpty() && ed.commit()) for (ItemStack it : out) { w.dropItem(at, it); n += it.getAmount(); }
        }
        ledger(plugin.clock().millis() + " POP_STRAYS shop=" + s.id + " n=" + n);
        fire(new ShopChange(s.id, ChangeType.STRAYS, view(s), p.getUniqueId(), Kind.POP_STRAYS, n));
        return Result.done(ShopTxn.DONE, n, view(s));
    }

    // ------------------------------------------------------------------ hoppers (plan § 3.4)
    /**
     * Every move into or out of a body is cancelled; nothing is changed inside the event (red team #6). A Hopper or a
     * Dropper pushing the shop's own item into a sell shop is only recorded; the tick task re-reads the real source.
     */
    @EventHandler(priority = EventPriority.LOWEST)
    void onMove(InventoryMoveItemEvent e) {
        ShopState src = byBody.isEmpty() ? null : shopOf(e.getSource()), dst = byBody.isEmpty() ? null : shopOf(e.getDestination());
        if (src == null && dst == null) {
            if (orphan(e.getSource()) || orphan(e.getDestination())) e.setCancelled(true);   // #6: closed for repairs
            return;
        }
        e.setCancelled(true);
        if (dst == null || src != null || dst.kind != ShopState.Kind.SELL || dst.sellTemplate == null || txn.frozen(dst.id)) return;
        InventoryHolder h = e.getSource().getHolder(false);
        if (!(h instanceof Hopper) && !(h instanceof Dropper)) return;     // Crafter, minecarts, anything else: refused
        Material want = templateMaterial(dst);
        if (want == null || e.getItem().getType() != want) return;
        BlockState bs = (BlockState) h;
        if (!bs.getWorld().isAutoSave()) return;      // #3: saves are off (backup, archive): nothing may arrive now
        String source = bs.getWorld().getName() + ":" + bs.getX() + ":" + bs.getY() + ":" + bs.getZ();
        feedQueue.computeIfAbsent(dst.id, k -> new LinkedHashMap<>()).merge(source, 1L, Long::sum);
    }

    /** A chest/barrel carrying a shop id that no shop file, tombstone or retired id knows (H-33, #6). */
    private boolean orphan(Inventory inv) {
        if (inv == null) return false;
        InventoryHolder h = inv.getHolder(false);
        if (h instanceof org.bukkit.block.DoubleChest dc) {
            return dc.getLeftSide(false) instanceof Container l && isOrphanBody(l.getBlock())
                    || dc.getRightSide(false) instanceof Container r && isOrphanBody(r.getBlock());
        }
        return h instanceof Container c && (c instanceof org.bukkit.block.Chest || c instanceof org.bukkit.block.Barrel) && isOrphanBody(c.getBlock());
    }

    /** A body whose shop nobody knows any more: guarded like a frozen shop (ContainerAccess.special, hoppers, breaking). */
    boolean isOrphanBody(Block b) {
        String id = bodyId(b);
        return id != null && txn.get(id) == null && !retired.contains(id);
    }

    private Material templateMaterial(ShopState s) {
        return templateMaterials.computeIfAbsent(s.sellTemplate.kind(), k -> ShopFiles.item(s.sellTemplate).getType());
    }

    private ShopState shopOf(Inventory inv) {
        if (inv == null) return null;
        InventoryHolder h = inv.getHolder(false);
        if (h instanceof Container c) return registered(c.getBlock());
        if (h instanceof org.bukkit.block.DoubleChest dc) {
            for (InventoryHolder side : new InventoryHolder[]{dc.getLeftSide(false), dc.getRightSide(false)})
                if (side instanceof Container c && registered(c.getBlock()) != null) return registered(c.getBlock());
        }
        return null;
    }

    /**
     * A container block edited so the change reaches disk (red team 12-24 #1). Bukkit's live inventory of a block entity
     * changes items WITHOUT setChanged(), and a chunk nothing else marks unsaved unloads without being written: the
     * hopper came back full from disk while the shop kept its items. A snapshot edited and applied with
     * update(true, false) runs setChanged(). Nothing reaches the world until commit(); an edit never committed is void.
     */
    static final class BlockEdit {
        final Container state;
        final Inventory inv;
        private BlockEdit(Container state) { this.state = state; this.inv = state.getSnapshotInventory(); }
        static BlockEdit of(Block b) {
            return b != null && b.getState(true) instanceof Container c ? new BlockEdit(c) : null;
        }
        boolean commit() { return state.update(true, false); }
    }

    /** End of tick: per shop, re-read each recorded source and take an exact count (one item per recorded push, as a
     *  hopper would) from a snapshot of it, credit them in ONE shop write, and only then apply the snapshots (marked
     *  changed). A refused or failed credit applies nothing: the sources keep their items. */
    private void processFeed() {
        Map<String, Map<String, Long>> q = new LinkedHashMap<>(feedQueue);
        feedQueue.clear();
        for (var e : q.entrySet()) {
            ShopState s = txn.get(e.getKey());
            if (s == null || s.sellTemplate == null) continue;
            long room = txn.feedRoom(s.id, s.sellTemplate);
            if (room <= 0) continue;
            Map<String, Long> taken = new LinkedHashMap<>();
            List<BlockEdit> edits = new ArrayList<>();
            for (var src : e.getValue().entrySet()) {
                if (room <= 0) break;
                BlockEdit ed = sourceEdit(src.getKey());
                if (ed == null) continue;
                long want = Math.min(room, src.getValue());
                long got = 0;
                for (int i = 0; i < ed.inv.getSize() && got < want; i++) {
                    ItemStack it = ed.inv.getItem(i);
                    if (it == null || it.isEmpty() || it.getType() != templateMaterial(s)) continue;
                    if (!ShopFiles.stack(it).same(s.sellTemplate)) continue;
                    int t = (int) Math.min(want - got, it.getAmount());
                    if (t == it.getAmount()) ed.inv.setItem(i, null);
                    else {
                        ItemStack less = it.clone();
                        less.setAmount(it.getAmount() - t);
                        ed.inv.setItem(i, less);
                    }
                    got += t;
                }
                if (got > 0) {
                    taken.put(src.getKey(), got);
                    edits.add(ed);
                    room -= got;
                }
            }
            if (taken.isEmpty()) continue;
            if (!txn.credit(s.id, s.sellTemplate, taken)) continue;      // nothing applied: the sources still hold them
            for (BlockEdit ed : edits) {
                boolean ok = ed.commit();
                if (plugin.testHooks().active()) {         // the e2e checks the source's chunk is marked to be written, at once
                    Block b = ed.state.getBlock();
                    plugin.testHooks().log("SMPSHOP", Map.of("event", "fed", "shop", s.id, "x", b.getX(), "z", b.getZ(),
                            "unsaved", String.valueOf(chunkUnsaved(b.getWorld(), b.getX() >> 4, b.getZ() >> 4))));
                }
                if (!ok) {                                      // (can't happen in one tick; never a dupe if it does)
                    txn.freezeShop(s.id, "a hopper feeding it changed under the feed: its arriving items are dropped by the next recovery");
                    fire(new ShopChange(s.id, ChangeType.FROZEN, view(txn.get(s.id)), null, null, 0));
                }
            }
            fire(new ShopChange(s.id, ChangeType.ARRIVED, view(txn.get(s.id)), null, null, taken.values().stream().mapToLong(Long::longValue).sum()));
        }
    }

    /** Tests only: the server's own "this chunk must be written" flag (mojmap names at runtime). */
    private static Object chunkUnsaved(World w, int cx, int cz) {
        try {
            Object level = w.getClass().getMethod("getHandle").invoke(w);
            Object src = level.getClass().getMethod("getChunkSource").invoke(level);
            Object ch = src.getClass().getMethod("getChunkNow", int.class, int.class).invoke(src, cx, cz);
            return ch == null ? "?" : ch.getClass().getMethod("isUnsaved").invoke(ch);
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return "? " + ex;
        }
    }

    /** Tests only: is the chunk still in memory? isChunkLoaded is false as soon as its tickets are gone; the server writes
     *  and drops it seconds later, and only then does loading it again read the disk. */
    private static Object chunkHeld(World w, int cx, int cz) {
        try {
            Object level = w.getClass().getMethod("getHandle").invoke(w);
            Object scheduler = level.getClass().getMethod("moonrise$getChunkTaskScheduler").invoke(level);
            Object holders = scheduler.getClass().getField("chunkHolderManager").get(scheduler);
            return holders.getClass().getMethod("getChunkHolder", int.class, int.class).invoke(holders, cx, cz) != null;
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return "? " + ex;
        }
    }

    private static BlockEdit sourceEdit(String key) {
        String[] p = key.split(":");
        World w = Bukkit.getWorld(p[0]);
        if (w == null) return null;
        int x = Integer.parseInt(p[1]), y = Integer.parseInt(p[2]), z = Integer.parseInt(p[3]);
        if (!w.isChunkLoaded(x >> 4, z >> 4)) return null;
        Block b = w.getBlockAt(x, y, z);
        return b.getType() == Material.HOPPER || b.getType() == Material.DROPPER ? BlockEdit.of(b) : null;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onWorldSave(WorldSaveEvent e) {
        txn.flushConfirmations();                          // #2: confirmations reach disk at every save
        if (!e.getWorld().isAutoSave()) return;           // #3: a save event while saves are off (save-off) counts nothing
        Map<String, Long> before = new HashMap<>();
        for (ShopState s : txn.shops()) if (!s.arriving.isEmpty() && e.getWorld().getName().equals(s.world)) before.put(s.id, s.arrivingCount());
        txn.worldSaved(e.getWorld().getName());
        before.forEach((id, was) -> {
            ShopState n = txn.get(id);
            if (n != null && n.arrivingCount() != was)
                fire(new ShopChange(id, ChangeType.STOCKED_FROM_ARRIVING, view(n), null, null, was - n.arrivingCount()));
        });
    }

    // ------------------------------------------------------------------ shutdown
    /** Clean stop: arriving items go back to their sources (or drop at them) before the final world save; the shop
     *  files are written without them. A crash instead lets recovery drop them (never doubled). */
    void shutdown() {
        for (Player p : Bukkit.getOnlinePlayers())                 // H-15: shop views hold nothing; close them anyway
            if (p.getOpenInventory().getTopInventory().getHolder(false) instanceof ShopScreen) p.closeInventory();
        for (ShopState s : List.copyOf(txn.shops())) {
            if (s.arriving.isEmpty()) continue;
            // every source must be in a loaded world, or the file keeps them all (dropped by the recovery that decides it)
            boolean all = true;
            for (ShopState.Arriving a : s.arriving) {
                String[] p = a.source().split(":");
                if (p.length != 4 || Bukkit.getWorld(p[0]) == null) all = false;
            }
            if (!all) continue;
            for (ShopState.Arriving a : txn.takeArrivingForShutdown(s.id)) {
                ItemStack it = ShopFiles.item(a.item());
                String[] p = a.source().split(":");
                World w = Bukkit.getWorld(p[0]);
                Block b = w.getBlockAt(Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3]));
                BlockEdit ed = BlockEdit.of(b);                      // #1: marked changed, so the final save writes it
                Map<Integer, ItemStack> left = ed == null ? Map.of(0, it) : ed.inv.addItem(it);
                if (ed != null && !ed.commit()) left = Map.of(0, it);
                for (ItemStack rest : left.values()) w.dropItem(b.getLocation().add(0.5, 1.1, 0.5), rest);
            }
        }
        txn.flushConfirmations();                              // #2: no stale "unconfirmed" entries after a clean stop
        try {
            if (ledgerOut != null) ledgerOut.close();
        } catch (IOException ignored) {
            // the ledger is append-only and flushed per line
        }
    }

    // ------------------------------------------------------------------ console: freeze | thaw | audit | recover
    private static void say(CommandSender to, String text) {
        to.sendMessage(Component.text("shops " + text, Brand.IRON));
    }

    LiteralArgumentBuilder<CommandSourceStack> adminNode() {
        return Commands.literal("shops")
                .executes(c -> { say(c.getSource().getSender(), status()); return SINGLE_SUCCESS; })
                .then(Commands.literal("freeze")
                        .executes(c -> freeze(c.getSource().getSender(), "op", 0))
                        .then(Commands.argument("reason", StringArgumentType.word())
                                .executes(c -> freeze(c.getSource().getSender(), StringArgumentType.getString(c, "reason"), 0))
                                .then(Commands.argument("lease", IntegerArgumentType.integer(30, 86_400))
                                        .executes(c -> freeze(c.getSource().getSender(), StringArgumentType.getString(c, "reason"),
                                                IntegerArgumentType.getInteger(c, "lease"))))))
                .then(Commands.literal("thaw")
                        .executes(c -> thaw(c.getSource().getSender(), "op"))
                        .then(Commands.argument("reason", StringArgumentType.word())
                                .executes(c -> thaw(c.getSource().getSender(), StringArgumentType.getString(c, "reason")))))
                .then(Commands.literal("audit").executes(c -> {
                    for (String l : audit()) say(c.getSource().getSender(), l);
                    return SINGLE_SUCCESS;
                }))
                .then(Commands.literal("recover").executes(c -> {
                    say(c.getSource().getSender(), recoverCommand());
                    return SINGLE_SUCCESS;
                }));
    }

    String status() {
        long live = txn.shops().stream().filter(s -> !s.ended).count();
        return "status: " + live + " shop(s), " + (txn.frozen() ? "FROZEN " + txn.frozenReasons() : "running")
                + (txn.needsRecovery() ? ", needs recovery" : "") + ", realm " + txn.realm();
    }

    /**
     * Freeze (the backup's pre-script; ops). The answer "shops frozen: <reason>" is the acknowledgement the backup
     * script waits for. With a lease (seconds), a "backup" freeze thaws itself if nobody renews it in time (the
     * backup container died mid-backup); renewing = freezing again.
     */
    private int freeze(CommandSender to, String reason, int lease) {
        txn.freeze(reason);
        if (reason.equals("backup")) freezeLeaseUntil = lease > 0 ? plugin.clock().millis() + lease * 1000L : 0;
        say(to, "frozen: " + reason + (lease > 0 ? " (lease " + lease + " s)" : "") + " [" + String.join(",", txn.frozenReasons()) + "]");
        plugin.testHooks().log("SMPSHOP", Map.of("event", "freeze", "reason", reason, "lease", lease));
        return SINGLE_SUCCESS;
    }

    private int thaw(CommandSender to, String reason) {
        boolean ok = txn.thaw(reason);
        if (reason.equals("backup")) freezeLeaseUntil = 0;
        if (ok) fire(new ShopChange("*", ChangeType.THAWED, null, null, null, 0));
        say(to, ok ? (txn.frozen() ? "thawed: " + reason + ", still frozen " + txn.frozenReasons() : "thawed: " + reason)
                : "thaw refused: the hard freeze after a failed write/read-back needs `smppolish shops recover` (nobody online) or a restart");
        plugin.testHooks().log("SMPSHOP", Map.of("event", "thaw", "reason", reason, "ok", ok));
        return SINGLE_SUCCESS;
    }

    /** Totals every item kind over every shop (stock + till + sign + arriving), by item type and kind. */
    List<String> audit() {
        Map<String, Long> total = new TreeMap<>();
        Map<String, String> names = new HashMap<>();
        for (ShopState s : txn.shops()) {
            List<Stack> all = new ArrayList<>();
            for (Stack[] a : new Stack[][]{s.stock, s.till, new Stack[]{s.sign}}) for (Stack x : a) if (x != null) all.add(x);
            for (ShopState.Arriving a : s.arriving) all.add(a.item());
            for (Stack x : all) {
                total.merge(x.kind(), (long) x.count(), Long::sum);
                names.computeIfAbsent(x.kind(), k -> typeOf(x));
            }
        }
        List<String> out = new ArrayList<>();
        out.add(status());
        total.forEach((k, v) -> out.add("audit: " + names.get(k) + " [" + k.substring(0, 12) + "] x " + v));
        return out;
    }

    private static String typeOf(Stack s) {
        try {
            return ShopFiles.item(s).getType().getKey().getKey();
        } catch (RuntimeException e) {
            return "?";
        }
    }

    /** Command recovery: refused unless every shop is frozen and nobody is online (every player file is final). */
    String recoverCommand() {
        if (!txn.frozen()) return "recover refused: freeze the shops first";
        if (!Bukkit.getOnlinePlayers().isEmpty()) return "recover refused: players are online";
        txn.clear();
        byBody.clear();
        files.unwritable.clear();
        loadAndRecover();
        boolean cleared = txn.clearRecovery();
        return "recovered (" + (cleared ? "the hard freeze is lifted; thaw the rest" : "some shops stay frozen for an op") + "): " + status();
    }

    // ------------------------------------------------------------------ test hooks (SMP_POLISH_TEST=1 only)
    private void hooks() {
        TestHooks t = plugin.testHooks();
        if (!t.active()) return;
        t.ledgerExtra(() -> {
            List<TestHooks.Held> all = new ArrayList<>();
            for (ShopState s : txn.shops()) {
                for (Stack[] a : new Stack[][]{s.stock, s.till, new Stack[]{s.sign}})
                    for (Stack x : a) if (x != null) all.add(new TestHooks.Held(s.world, s.x, s.y, s.z, ShopFiles.item(x)));
                for (ShopState.Arriving a : s.arriving) all.add(new TestHooks.Held(s.world, s.x, s.y, s.z, ShopFiles.item(a.item())));
            }
            return all;
        });
        state(t, "shops", a -> {
            List<Map<String, Object>> l = new ArrayList<>();
            for (ShopState s : txn.shops()) l.add(dump(s));
            return Map.of("shops", l, "frozen", List.copyOf(txn.frozenReasons()), "needsRecovery", txn.needsRecovery(),
                    "realm", txn.realm(), "swept", sweptMarkers, "checkFailures", txn.checkFailures, "status", status());
        });
        state(t, "shop-sign", a -> {                             // `state shop-sign <player> [n]`
            String[] v = a.trim().split("\\s+");
            Player p = Bukkit.getPlayerExact(v[0]);
            if (p == null) return Map.of("error", "no player");
            ItemStack s = shopSignItem();
            s.setAmount(v.length > 1 ? Integer.parseInt(v[1]) : 1);
            p.getInventory().addItem(s);
            return Map.of("given", true);
        });
        // `state shop-run <player> <json>`: a Request built from JSON, run exactly like B's callbacks do
        state(t, "shop-run", a -> {
            int sp = a.indexOf(' ');
            Player p = Bukkit.getPlayerExact(sp < 0 ? a : a.substring(0, sp));
            if (p == null || sp < 0) return Map.of("error", "state shop-run <player> <json>");
            com.google.gson.JsonObject j = com.google.gson.JsonParser.parseString(a.substring(sp + 1)).getAsJsonObject();
            Kind k = Kind.valueOf(j.get("kind").getAsString());
            String shop = j.has("shop") ? j.get("shop").getAsString() : null;
            long nonce = j.has("nonce") ? j.get("nonce").getAsLong() : issueNonce(p, k == Kind.SETUP ? "setup" : String.valueOf(shop));
            SetupSpec su = null;
            if (k == Kind.SETUP) {
                Block b = p.getWorld().getBlockAt(j.get("x").getAsInt(), j.get("y").getAsInt(), j.get("z").getAsInt());
                su = new SetupSpec(b, ShopKind.valueOf(j.get("type").getAsString()), slotBytes(p, j, "sellSlot"), slotBytes(p, j, "paySlot"),
                        j.get("amount").getAsLong(), j.get("price").getAsLong(), !j.has("showLocation") || j.get("showLocation").getAsBoolean());
            }
            SettingsSpec st = null;
            if (k == Kind.SETTINGS) st = new SettingsSpec(optL(j, "amount"), optL(j, "price"), optB(j, "listed"), optB(j, "paused"),
                    optB(j, "showLocation"), j.has("listingId") ? j.get("listingId").getAsString() : null, slotBytes(p, j, "listingPaySlot"), optL(j, "listingPrice"));
            ShopState s = shop == null ? null : txn.get(shop);
            Request r = new Request(k, shop, nonce, j.has("termsRev") ? j.get("termsRev").getAsInt() : s == null ? 0 : s.termsRev,
                    j.has("listingId") && k == Kind.BUY ? j.get("listingId").getAsString() : null,
                    j.has("listingRev") ? j.get("listingRev").getAsInt() : 0, j.has("listingPrice") && k == Kind.BUY ? j.get("listingPrice").getAsLong() : 0,
                    j.has("want") ? j.get("want").getAsLong() : 1, j.has("playerSlot") ? j.get("playerSlot").getAsInt() : -1,
                    j.has("shopSlot") ? j.get("shopSlot").getAsInt() : -1, j.has("half") && j.get("half").getAsBoolean(), su, st);
            Result res = run(p, r);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("ok", res.ok());
            m.put("key", res.messageKey());
            m.put("count", res.count());
            m.put("shop", res.after() == null ? (s == null ? "" : s.id) : res.after().id());
            m.put("nonce", nonce);
            return m;
        });
        state(t, "shop-nonce", a -> {                            // `state shop-nonce <player> <shop|setup>`
            String[] v = a.trim().split("\\s+");
            Player p = Bukkit.getPlayerExact(v[0]);
            return p == null ? Map.of("error", "no player") : Map.of("nonce", issueNonce(p, v[1]));
        });
        state(t, "shop-crash", a -> {                            // `state shop-crash <point>`: the next txn stops there
            if (a.trim().equals("EVICT_BODY")) { evictStop = true; return Map.of("armed", "EVICT_BODY"); }
            ShopTxn.Point pt = ShopTxn.Point.valueOf(a.trim().toUpperCase(java.util.Locale.ROOT).replace('-', '_'));
            txn.crashAt(pt, () -> {
                if (pt == ShopTxn.Point.PLAYER_TEMP) fakePlayerTemp();
                plugin.getLogger().warning("TEST: shop crash point " + pt + " reached, the main thread stops here (kill -9 me)");
                stopHere(pt.name());
            });
            return Map.of("armed", pt.name());
        });
        state(t, "shop-savefail", a -> {                         // `state shop-savefail <player>`: the next save is lost
            saveFails.add(a.trim());
            return Map.of("armed", a.trim());
        });
        state(t, "shop-mark", a -> {                            // `state shop-mark <player> <x> <y> <z>`: as if they placed it
            String[] v = a.trim().split("\\s+");
            Player p = Bukkit.getPlayerExact(v[0]);
            if (p == null) return Map.of("error", "no player");
            Block b = p.getWorld().getBlockAt(Integer.parseInt(v[1]), Integer.parseInt(v[2]), Integer.parseInt(v[3]));
            if (!(b.getState() instanceof TileState ts)) return Map.of("error", "not a block entity");
            ts.getPersistentDataContainer().set(PLACER, PersistentDataType.STRING, p.getUniqueId().toString());
            ts.update(true, false);
            return Map.of("marked", true);
        });
        state(t, "shop-stale", a -> { verifyBodies(); return Map.of("ok", true); });
        state(t, "shop-chunk", a -> {                   // `shop-chunk <world> x z`: is the chunk loaded (unload tests)
            String[] v = a.trim().split("\\s+");
            World w = Bukkit.getWorld(v[0]);
            int cx = Integer.parseInt(v[1]) >> 4, cz = Integer.parseInt(v[2]) >> 4;
            boolean loaded = w != null && w.isChunkLoaded(cx, cz);
            return Map.of("loaded", loaded, "unsaved", loaded ? chunkUnsaved(w, cx, cz) : "?", "held", w != null ? chunkHeld(w, cx, cz) : "?");
        });
        state(t, "shop-live-edit", a -> {               // `shop-live-edit <world> x y z <slot>`: Bukkit's live inventory edit
            String[] v = a.trim().split("\\s+");              // (red team #1 evidence: does it mark the chunk?)
            Block b = Bukkit.getWorld(v[0]).getBlockAt(Integer.parseInt(v[1]), Integer.parseInt(v[2]), Integer.parseInt(v[3]));
            if (v.length > 5 && v[5].equals("snapshot")) { b.getState(true); return Map.of("ok", true); }
            if (v.length > 5 && v[5].equals("snapshot-live")) {
                if (!(b.getState(true) instanceof Container sc)) return Map.of("error", "not a container");
                sc.getInventory().setItem(Integer.parseInt(v[4]), null);
                return Map.of("ok", true);
            }
            if (!(b.getState(false) instanceof Container c)) return Map.of("error", "not a container");
            if (v.length > 5 && v[5].equals("setitem-copy")) {
                ItemStack cur = c.getInventory().getItem(Integer.parseInt(v[4]));
                ItemStack less = cur.clone();
                less.setAmount(cur.getAmount() - 1);
                c.getInventory().setItem(Integer.parseInt(v[4]), less);
                return Map.of("ok", true);
            }
            ItemStack it = c.getInventory().getItem(Integer.parseInt(v[4]));
            if (it != null && it.getAmount() > 1) it.setAmount(it.getAmount() - 1);
            else c.getInventory().setItem(Integer.parseInt(v[4]), null);
            return Map.of("ok", true);
        });
        state(t, "shop-body-id", a -> {                 // `shop-body-id <world> x y z <id>`: a stale/foreign body id (#6)
            String[] v = a.trim().split("\\s+");
            Block b = Bukkit.getWorld(v[0]).getBlockAt(Integer.parseInt(v[1]), Integer.parseInt(v[2]), Integer.parseInt(v[3]));
            if (!(b.getState() instanceof TileState ts)) return Map.of("error", "not a block entity");
            ts.getPersistentDataContainer().set(BODY, PersistentDataType.STRING, v[4]);
            ts.update(true, false);
            Player near = Bukkit.getOnlinePlayers().stream().findFirst().orElse(null);
            return Map.of("ok", true, "orphan", isOrphanBody(b), "why", near == null ? "" : plugin.containerAccess().why(near, b));
        });
        state(t, "shop-fp-ledger", a -> fpLedger());
        state(t, "shop-audit", a -> Map.of("lines", audit()));
        t.reset("shops", () -> {
            for (ShopState s : List.copyOf(txn.shops())) {
                try { files.delete(s.id); } catch (IOException ignored) { /* test reset */ }
            }
            files.unwritable.clear();
            txn.clear();
            byBody.clear();
            feedQueue.clear();
            viewCache.clear();
            opens.clear();
            txn.thaw("backup");
            txn.thaw("op");
            txn.clearRecovery();
            freezeLeaseUntil = 0;
            saveFails.clear();
            writeIndex();
            sweptMarkers = 0;
        });
    }

    private static void state(TestHooks t, String name, java.util.function.Function<String, Object> f) {
        t.state(name, a -> f.apply(a == null ? "" : a));
    }

    private static Long optL(com.google.gson.JsonObject j, String k) { return j.has(k) ? j.get(k).getAsLong() : null; }
    private static Boolean optB(com.google.gson.JsonObject j, String k) { return j.has(k) ? j.get(k).getAsBoolean() : null; }

    private static byte[] slotBytes(Player p, com.google.gson.JsonObject j, String k) {
        if (!j.has(k)) return null;
        ItemStack it = p.getInventory().getItem(j.get(k).getAsInt());
        return it == null || it.isEmpty() ? null : ShopFiles.stack(it).one();   // (canonical, like B's templates after decode)
    }

    private void fakePlayerTemp() {
        try {
            File f = File.createTempFile(UUID.randomUUID() + "-", ".dat", ShopFiles.playerData(levelFolder));
            Files.write(f.toPath(), new byte[]{31, 1, 2, 3});
        } catch (IOException ignored) {
            // only a stand-in for Paper's half-written temp file
        }
    }

    private Map<String, Object> dump(ShopState s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", s.id);
        m.put("owner", s.ownerName == null ? "" : s.ownerName);
        m.put("kind", s.kind == null ? "" : s.kind.name());
        m.put("world", String.valueOf(s.world));
        m.put("x", s.x); m.put("y", s.y); m.put("z", s.z);
        m.put("ended", s.ended);
        m.put("lost", s.lost);
        m.put("evicted", s.evicted);
        m.put("tellOwner", s.tellOwner);
        m.put("frozen", txn.shopFrozen(s.id) == null ? "" : txn.shopFrozen(s.id));
        m.put("termsRev", s.termsRev);
        m.put("amount", s.amount);
        m.put("price", s.price);
        m.put("stock", items(s.stock));
        m.put("till", items(s.till));
        m.put("sign", s.sign == null ? 0 : s.sign.count());
        m.put("arriving", s.arrivingCount());
        List<Map<String, Object>> ls = new ArrayList<>();
        for (ShopState.Listing l : s.listings.values())
            ls.add(Map.of("id", l.id(), "slot", l.slot(), "price", l.price(), "rev", l.rev(), "fp", ShopRules.fingerprint(s.stock[l.slot()])));
        m.put("listings", ls);
        m.put("journal", s.journal.size());
        m.put("newestConfirmed", s.newest() == null || s.newest().confirmed());
        m.put("writeCounter", s.writeCounter);
        m.put("strays", strays(s));
        m.put("sales", s.sales);
        return m;
    }

    private static List<Map<String, Object>> items(Stack[] a) {
        List<Map<String, Object>> l = new ArrayList<>();
        for (int i = 0; i < a.length; i++) {
            if (a[i] == null) continue;
            Map<String, Object> m = new LinkedHashMap<>(TestHooks.item(ShopFiles.item(a[i])));
            m.put("slot", i);
            m.put("fp", a[i].kind().substring(0, 16));
            l.add(m);
        }
        return l;
    }

    /** By full item fingerprint (type + every component): online players (+ cursor), every shop, every body's own
     *  inventory, and the display-marker count (in inventories and on the ground; must stay 0). */
    private Map<String, Object> fpLedger() {
        Map<String, Long> players = new TreeMap<>(), shops = new TreeMap<>(), bodies = new TreeMap<>();
        long markers = 0;
        for (Player p : Bukkit.getOnlinePlayers()) {
            for (ItemStack it : p.getInventory().getContents()) { fp(players, it); if (marked(it)) markers++; }
            fp(players, p.getItemOnCursor());
        }
        for (ShopState s : txn.shops()) {
            for (Stack[] a : new Stack[][]{s.stock, s.till, new Stack[]{s.sign}}) for (Stack x : a) if (x != null) fp(shops, ShopFiles.item(x));
            for (ShopState.Arriving a : s.arriving) fp(shops, ShopFiles.item(a.item()));
            World w = s.world == null ? null : Bukkit.getWorld(s.world);
            if (w != null && w.isChunkLoaded(s.x >> 4, s.z >> 4)) {
                Inventory inv = ContainerAccess.inventory(w.getBlockAt(s.x, s.y, s.z));
                if (inv != null) for (ItemStack it : inv.getContents()) fp(bodies, it);
            }
        }
        for (World w : Bukkit.getWorlds()) for (Item e : w.getEntitiesByClass(Item.class)) if (marked(e.getItemStack())) markers++;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("players", players);
        out.put("shops", shops);
        out.put("bodies", bodies);
        out.put("markers", markers);
        out.put("swept", sweptMarkers);
        out.put("names", fpNames);
        return out;
    }

    private static boolean marked(ItemStack it) {
        return it != null && !it.isEmpty() && it.hasItemMeta() && it.getPersistentDataContainer().has(DISPLAY_MARKER);
    }

    private final Map<String, String> fpNames = new TreeMap<>();   // fp -> the item's components (diagnosis)

    private void fp(Map<String, Long> into, ItemStack it) {
        if (it == null || it.isEmpty()) return;
        String k = it.getType().getKey().getKey() + "#" + ShopFiles.stack(it).kind().substring(0, 12);   // (canonical, like the shops)
        into.merge(k, (long) it.getAmount(), Long::sum);
        if (fpNames.size() < 500) fpNames.putIfAbsent(k, it.hasItemMeta() ? it.getItemMeta().getAsComponentString() : "");
    }
}
