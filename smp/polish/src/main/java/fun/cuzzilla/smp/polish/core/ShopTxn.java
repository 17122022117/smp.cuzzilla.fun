package fun.cuzzilla.smp.polish.core;

import fun.cuzzilla.smp.polish.core.ShopItems.Stack;
import fun.cuzzilla.smp.polish.core.ShopRules.Plan;
import fun.cuzzilla.smp.polish.core.ShopState.Entry;
import fun.cuzzilla.smp.polish.core.ShopState.Listing;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * Chest shops: THE transaction (docs/CHEST-SHOPS-PLAN.md § 4). Pure: the player, the disk and the clock come in through
 * small ports, so the whole engine runs in JUnit against fakes with crash injection, and in the server behind the
 * Bukkit adapter (Shops.java). It also owns the registry, the freeze, the nonces, the rate caps, settings writes, the
 * hopper feed's "arriving" items and recovery: every write of a shop file goes through {@link #write} (one writer,
 * main thread, a write counter that only grows).
 * <p>
 * The order inside {@link #run}: 0 settle → 1 read → 2 plan (copies) → 3 check (conservation) → 4 apply in memory
 * (stamp first, then slots, re-count) → 5 journal (shop file, unconfirmed) → 6 save the player + read the stamp back
 * (confirm) → 7 after. A failure before 5 leaves nothing durable and is reverted; a failure in 5 or 6 reverts the
 * player in memory and freezes every shop until recovery (which decides from the player's saved stamp).
 */
public final class ShopTxn {

    /** Test-only: thrown by a crash hook to stand for the process dying at that point (never caught here). */
    public static final class Crash extends Error {
        public Crash(String where) { super("crash at " + where, null, false, false); }
    }

    /** The crash points of plan § 4 (each one has a test). */
    public enum Point { SETTLED, READ, PLANNED, CHECKED, APPLIED, FILE_TEMP, FILE_WRITTEN, PLAYER_TEMP, PLAYER_SAVED, CONFIRMED }

    public enum Op { BUY, SELL_TO_SHOP, STOCK_IN, STOCK_OUT, TILL_IN, TILL_OUT, SETUP, SETTINGS, CLOSE, COLLECT_LOST, BREAK_EMPTY }

    /** The player side of a transaction (the adapter: a live Player; tests: a fake with a fake player file). */
    public interface PlayerPort {
        UUID id();
        String name();
        /** The 36 storage slots, a fresh copy (null = empty). */
        Stack[] storage();
        int heldSlot();
        /** Puts one storage slot (memory). */
        void set(int slot, Stack s);
        /** The player's own shop counter (their PDC, memory). */
        long pseq();
        void setPseq(long v);
        /** Saves the player's file (Paper: synchronous; may fail silently). */
        void save();
        /** The stamp in the player's SAVED file, read the way a join reads it (.dat, then .dat_old); -1 = no file.
         *  Throws when the file exists but can't be read. */
        long savedPseq();
    }

    /** The shop files. {@code midWrite} runs after the temp file is written and before it replaces the old file. */
    public interface Disk {
        void write(ShopState s, Runnable midWrite) throws IOException;
        void delete(String id) throws IOException;
    }

    /** Step 0 facts only the server knows (the adapter computes them right before the call). */
    public record Facts(boolean online, boolean alive, boolean sameWorld, boolean inReach, boolean modeOk,
                        boolean otherScreen, boolean pendingWrite, boolean cursorEmpty, boolean bodyOk) {
        public static Facts ok() { return new Facts(true, true, true, true, true, false, false, true, true); }
    }

    /** A setup (templates already decoded by the adapter; sell null for a showcase). */
    public record Setup(String world, int x, int y, int z, String bodyType, ShopState.Kind kind, Stack sell, Stack pay,
                        long amount, long price, boolean showLocation, String signKind, String ownerName) {}

    /** A settings change (null = unchanged). */
    public record Settings(Long amount, Long price, Boolean listed, Boolean paused, Boolean showLocation,
                           String listingId, Stack listingPay, Long listingPrice) {}

    public record Req(Op op, String shopId, long nonce, int termsRev, String listingId, int listingRev, long listingPrice,
                      long want, int playerSlot, int shopSlot, boolean half, Setup setup, Settings settings) {
        public static Req of(Op op, String shopId, long nonce) {
            return new Req(op, shopId, nonce, 0, null, 0, 0, 0, -1, -1, false, null, null);
        }
    }

    public record Outcome(boolean ok, String key, long n, ShopState after) {
        static Outcome no(String key, ShopState s) { return new Outcome(false, key, 0, s); }
    }

    /** What the engine reports back (adapter: displays, notifications, the ledger log, alerts). */
    public interface Events {
        default void committed(Op op, UUID player, ShopState before, ShopState after, long n) {}
        default void frozen(String reason) {}
        default void alert(String text) {}
        default void ledger(String line) {}
        default void changed(ShopState after) {}
    }

    /** Limits (config `shops:`). */
    public record Config(int stacksCap, int perTick, int perSecond, long feedCap, long feedWindowMs, int maxStackBytes,
                         long maxShopBytes, int perPlayer) {
        public static Config defaults() { return new Config(9, 20, 8, 256, 300_000, 256 * 1024, 8L * 1024 * 1024, 10); }
    }

    // keys of step 0 (config.yml messages, "# --- shops: core messages")
    public static final String FROZEN = "shop-frozen";
    public static final String GONE = "shop-gone";
    public static final String NOT_NOW = "shop-not-now";
    public static final String MODE = "shop-mode";
    public static final String TOO_FAR = "shop-too-far";
    public static final String TAP_AGAIN = "shop-tap-again";
    public static final String ONE_MOMENT = "shop-one-moment";
    public static final String CURSOR = "shop-cursor";
    public static final String STALE = "shop-stale";
    public static final String OWN = "shop-own";
    public static final String NOT_YOURS = "shop-not-yours";
    public static final String SLOW = "shop-slow-down";
    public static final String NOT_LOST = "shop-not-lost";
    public static final String ERROR = "shop-error";
    public static final String LIMIT = "shop-limit";
    public static final String DONE = "shop-done";

    private final Config cfg;
    private final Disk disk;
    private final LongSupplier clock;
    private final Random rnd;
    private final Events events;
    private String realm;
    private final Map<String, ShopState> shops = new LinkedHashMap<>();
    private final Map<String, String> shopFrozen = new HashMap<>();      // per-shop freeze (unreadable, realm, anomaly)
    private final Set<String> frozen = new LinkedHashSet<>();            // global freeze reasons
    private boolean needsRecovery;
    private final Map<UUID, LinkedHashMap<Long, String>> nonces = new HashMap<>();
    private final Map<UUID, Deque<Long>> recent = new HashMap<>();
    private int thisTick;
    private final Map<String, Long> worldSaves = new HashMap<>();
    private final Map<String, Deque<long[]>> feedWindow = new HashMap<>();
    private Point crashAt;                                               // test hook: the next run stops here
    private Runnable crashAction;
    /** Test counter: conservation mismatches caught at step 3 (must stay 0). */
    public long checkFailures;
    /** Tests only: rewrites a plan before step 3, to prove the conservation check catches a planner bug. */
    java.util.function.UnaryOperator<Plan> planTamper;

    public ShopTxn(Config cfg, Disk disk, String realm, LongSupplier clock, Random rnd, Events events) {
        this.cfg = cfg;
        this.disk = disk;
        this.realm = realm;
        this.clock = clock;
        this.rnd = rnd;
        this.events = events;
    }

    // ------------------------------------------------------------------ registry
    /** Loads a shop read from its file (adapter, before recovery). */
    public void load(ShopState s) { shops.put(s.id, s); }

    public ShopState get(String id) { return shops.get(id); }

    public Collection<ShopState> shops() { return java.util.Collections.unmodifiableCollection(shops.values()); }

    /** A shop that can't be used (unreadable file, undecodable stack, realm mismatch, journal anomaly). */
    public void freezeShop(String id, String why) {
        shopFrozen.put(id, why);
        events.alert("shop " + id + " frozen: " + why);
    }

    public String shopFrozen(String id) { return shopFrozen.get(id); }

    public boolean frozen() { return !frozen.isEmpty(); }

    public Set<String> frozenReasons() { return Set.copyOf(frozen); }

    public boolean needsRecovery() { return needsRecovery; }

    public boolean frozen(String id) { return frozen() || shopFrozen.containsKey(id); }

    /** Freezes every shop (a backup, a failed write, player data saving off). */
    public void freeze(String reason) {
        if (frozen.add(reason)) events.frozen(reason);
    }

    /** Lifts one freeze reason. The hard freeze after a failed write/read-back ("needs-recovery") only goes through
     *  {@link #clearRecovery}; every other reason (a backup's, an op's) can always be lifted, also meanwhile, so a
     *  backup's thaw never leaves its own freeze behind. */
    public boolean thaw(String reason) {
        if (needsRecovery && reason.equals("needs-recovery")) return false;
        frozen.remove(reason);
        return true;
    }

    /**
     * A player named in an unconfirmed journal entry anywhere (a shop recovery couldn't decide yet: its world isn't
     * loaded, a realm mismatch, an unreadable file). Their saved stamp decides that entry, so it must not move until it
     * is decided: any later transaction would push it past the entry's and a later recovery would wrongly confirm.
     */
    public boolean unresolvedFor(UUID player) {
        for (ShopState s : shops.values()) {
            Entry e = s.newest();
            if (e != null && !e.confirmed() && player.equals(e.player())) return true;
        }
        return false;
    }

    /** Confirmations live in memory until the shop's next write; these shops have one not yet on disk. */
    private final Set<String> confirmUnwritten = new java.util.LinkedHashSet<>();

    /** Writes every confirmation that only lives in memory (each world save, clean shutdown): after a clean restart
     *  no shop carries a stale "unconfirmed" entry. Returns how many shops were written. */
    public int flushConfirmations() {
        int n = 0;
        for (String id : List.copyOf(confirmUnwritten)) {
            ShopState s = shops.get(id);
            Entry e = s == null ? null : s.newest();
            if (e == null || !e.confirmed()) { confirmUnwritten.remove(id); continue; }
            if (write(s.copy(), s)) n++;                      // (write() drops it from the set; a refused write keeps it)
        }
        return n;
    }

    /** Arriving items need this much time as well as the saves (the adapter sets 2x the autosave interval). */
    private long arrivingMinMs = 0;
    public void arrivingMinMs(long ms) { arrivingMinMs = Math.max(0, ms); }

    /** The freeze reason of a shop whose world wasn't loaded when recovery ran (re-tried when it loads). */
    public static final String WORLD_NOT_LOADED = "its world isn't loaded: ";

    private void failHard(String why) {
        needsRecovery = true;
        freeze("needs-recovery");
        events.alert("shops frozen: " + why + " (run `smppolish shops recover` with nobody online, or restart)");
    }

    /** Per-tick reset (the adapter calls this every tick). */
    public void tick() { thisTick = 0; }

    /** Test hook: the next transaction stops at this point (the action runs there: a Crash, or the e2e's sleep). */
    public void crashAt(Point p, Runnable action) {
        crashAt = p;
        crashAction = action;
    }

    private void hook(Point p) {
        if (crashAt == p) {
            Runnable a = crashAction;
            crashAt = null;
            crashAction = null;
            a.run();
        }
    }

    // ------------------------------------------------------------------ nonces + rate
    public long issueNonce(UUID player, String shopId) {
        LinkedHashMap<Long, String> m = nonces.computeIfAbsent(player, k -> new LinkedHashMap<>());
        long n;
        do n = rnd.nextLong() & Long.MAX_VALUE; while (n == 0 || m.containsKey(n));
        m.put(n, shopId);
        while (m.size() > 64) m.remove(m.keySet().iterator().next());
        return n;
    }

    /** A quit, a death, a gamemode change: every offer of that session is gone. */
    public void endSession(UUID player) {
        nonces.remove(player);
    }

    private boolean consume(UUID player, long nonce, String shopId) {
        LinkedHashMap<Long, String> m = nonces.get(player);
        if (m == null) return false;
        String s = m.get(nonce);
        if (s == null || !s.equals(shopId)) return false;
        m.remove(nonce);
        return true;
    }

    private boolean rateOk(UUID player) {
        long now = clock.getAsLong();
        Deque<Long> d = recent.computeIfAbsent(player, k -> new ArrayDeque<>());
        while (!d.isEmpty() && now - d.peekFirst() >= 1000) d.pollFirst();
        if (d.size() >= cfg.perSecond()) return false;
        d.addLast(now);
        return true;
    }

    // ------------------------------------------------------------------ the transaction
    /** Runs one request (main thread). Never throws except a test {@link Crash}. */
    public Outcome run(PlayerPort p, Facts f, Req r) {
        if (r == null || r.op() == null) return Outcome.no(ERROR, null);
        if (r.op() == Op.SETTINGS) return settings(p, f, r);
        ShopState s = r.op() == Op.SETUP ? null : shops.get(r.shopId());
        // ---- 0 settle
        String why = settle(p, f, r, s);
        if (why != null) return Outcome.no(why, s);
        hook(Point.SETTLED);
        // ---- 1 read (the REAL contents: the player's slots now, the shop's committed state)
        Stack[] before = p.storage();
        hook(Point.READ);
        // ---- 2 plan on copies
        Plan plan;
        String newId = null;
        ShopState base = s;
        if (r.op() == Op.SETUP) {
            Setup su = r.setup();
            if (su == null || !ShopRules.termsOk(su.amount(), su.price(), su.sell(), su.pay(), cfg.stacksCap())
                    || (su.kind() != ShopState.Kind.SHOWCASE) == (su.sell() == null)) return Outcome.no(ShopRules.BAD_TERMS, null);
            if (tooBig(su.sell()) || tooBig(su.pay())) return Outcome.no(ShopRules.TOO_BIG, null);
            if (owned(p.id(), su.world()) >= cfg.perPlayer()) return Outcome.no(LIMIT, null);
            for (ShopState o : shops.values())
                if (!o.ended && !o.lost && o.world.equals(su.world()) && o.x == su.x() && o.y == su.y() && o.z == su.z()) return Outcome.no(GONE, null);
            plan = ShopRules.signIn(before, su.signKind(), p.heldSlot());
            newId = newId();
            base = new ShopState();
            base.id = newId;
            base.ended = true;                 // "before" of a setup: no shop
            base.owner = p.id();
        } else {
            plan = switch (r.op()) {
                case BUY -> s.kind == ShopState.Kind.SHOWCASE
                        ? ShopRules.buyListing(s, before, r.listingId(), r.listingRev(), r.listingPrice())
                        : ShopRules.buy(s, before, Math.max(1, r.want()));
                case SELL_TO_SHOP -> ShopRules.sellToShop(s, before, Math.max(1, r.want()));
                case STOCK_IN -> stockInAllowed(s, before, r.playerSlot())
                        ? ShopRules.stockIn(s, before, r.playerSlot(), r.half(), newId())
                        : Plan.no(ShopRules.TOO_BIG);
                case STOCK_OUT -> ShopRules.stockOut(s, before, r.shopSlot(), r.half());
                case TILL_IN -> ShopRules.tillIn(s, before, r.playerSlot(), r.half());
                case TILL_OUT -> ShopRules.tillOut(s, before, r.shopSlot(), r.half());
                case CLOSE, COLLECT_LOST -> ShopRules.close(s, before);
                case BREAK_EMPTY -> ShopRules.signBack(s, before);
                default -> Plan.no(ERROR);
            };
        }
        if (!plan.ok()) return Outcome.no(plan.refusal(), s);
        if (planTamper != null) plan = planTamper.apply(plan);      // tests only: a buggy planner
        hook(Point.PLANNED);
        // ---- 3 check: conservation per kind on the copies, and the player only touched what the plan says
        Stack[] arrivingBefore = arriving(base);
        Map<String, Long> was = ShopItems.tally(before, base.stock, base.till, new Stack[]{base.sign}, arrivingBefore);
        Map<String, Long> will = ShopItems.tally(plan.player(), plan.stock(), plan.till(), new Stack[]{plan.sign()}, arrivingBefore);
        if (!was.equals(will) || plan.player().length != before.length || !exchangeOk(r.op(), base, before, plan)) {
            checkFailures++;
            events.alert("SEVERE conservation check failed (" + r.op() + " " + (s == null ? newId : s.id) + "): " + was + " vs " + will);
            return Outcome.no(ERROR, s);
        }
        hook(Point.CHECKED);
        // ---- 4 apply in memory: the stamp first, then only the changed slots; re-count against the plan
        long k = p.pseq();
        try {
            p.setPseq(k + 1);
            for (int i = 0; i < before.length; i++)
                if (before[i] == null ? plan.player()[i] != null : !before[i].equals(plan.player()[i])) p.set(i, plan.player()[i]);
            if (!ShopItems.sameSlots(p.storage(), plan.player())) throw new IllegalStateException("re-count mismatch");
        } catch (RuntimeException e) {
            revert(p, before, k);
            events.alert("shop transaction reverted at apply: " + e);
            return Outcome.no(ERROR, s);
        }
        hook(Point.APPLIED);
        // ---- 5 journal: the shop file with the NEW contents and an UNCONFIRMED entry holding the old ones
        ShopState next = base.copy();
        if (r.op() == Op.SETUP) setUp(next, r.setup(), p);
        next.stock = plan.stock();
        next.till = plan.till();
        next.sign = plan.sign();
        next.listings = new LinkedHashMap<>(plan.listings());
        if (r.op() == Op.CLOSE || r.op() == Op.COLLECT_LOST || r.op() == Op.BREAK_EMPTY) {
            if (!next.holdsAnything()) next.ended = true;
        }
        if (r.op() == Op.BUY) { next.sales += plan.n(); next.itemsSold += r.listingId() != null ? 1 : plan.n() * base.amount; }
        if (r.op() == Op.SELL_TO_SHOP) { next.sales += plan.n(); next.itemsBought += plan.n() * base.amount; }
        next.append(new Entry(realm, p.id(), k + 1, base.snapshot(), false, r.op().name(), clock.getAsLong()));
        thin(next);
        next.writeCounter = base.writeCounter + 1;
        try {
            disk.write(next, () -> hook(Point.FILE_TEMP));
        } catch (IOException | RuntimeException e) {
            revert(p, before, k);
            failHard("shop file write failed (" + next.id + "): " + e);
            return Outcome.no(FROZEN, s);
        }
        hook(Point.FILE_WRITTEN);
        // ---- 6 save the player, then read the stamp back through the join loader
        hook(Point.PLAYER_TEMP);
        long back;
        try {
            p.save();
            hook(Point.PLAYER_SAVED);
            back = p.savedPseq();
        } catch (RuntimeException e) {
            back = Long.MIN_VALUE;
        }
        if (back != k + 1) {
            // the player's file doesn't have it: undo in memory; the shop file keeps the unconfirmed entry and every
            // shop stays frozen until a recovery decides from the player's saved stamp (nobody online / restart)
            revert(p, before, k);
            try { p.save(); } catch (RuntimeException ignored) { /* best effort: the file should match memory again */ }
            failHard("player save read-back failed (wanted " + (k + 1) + ", read " + back + ")");
            return Outcome.no(FROZEN, s);
        }
        List<Entry> j = next.journal;
        j.set(j.size() - 1, j.get(j.size() - 1).confirm());   // confirmed in memory; written with the next write
        shops.put(next.id, next);                              // (or the next world save / clean stop: flushConfirmations)
        confirmUnwritten.add(next.id);
        hook(Point.CONFIRMED);
        // ---- 7 after
        events.ledger(ledgerLine(r.op(), p, base, next, plan.n(), k + 1));
        events.committed(r.op(), p.id(), base, next, plan.n());
        events.changed(next);
        return new Outcome(true, DONE, plan.n(), next);
    }

    private static Stack[] arriving(ShopState s) {
        Stack[] a = new Stack[s.arriving.size()];
        for (int i = 0; i < a.length; i++) a[i] = s.arriving.get(i).item();
        return a;
    }

    /** The player's side of the plan matches what the op may do to a player (a guard against planner bugs). */
    private static boolean exchangeOk(Op op, ShopState s, Stack[] before, Plan plan) {
        Map<String, Long> b = ShopItems.tally(before), a = ShopItems.tally(plan.player());
        Map<String, Long> delta = new HashMap<>();
        a.forEach((k, v) -> delta.merge(k, v, Long::sum));
        b.forEach((k, v) -> delta.merge(k, -v, Long::sum));
        delta.values().removeIf(v -> v == 0);
        long n = plan.n();
        return switch (op) {
            case BUY -> {
                if (s.kind == ShopState.Kind.SHOWCASE) yield true;   // the listing stack vs its price: conservation covers it
                Map<String, Long> want = new HashMap<>();
                want.merge(s.payTemplate.kind(), -n * s.price, Long::sum);
                want.merge(s.sellTemplate.kind(), n * s.amount, Long::sum);
                want.values().removeIf(v -> v == 0);
                yield want.equals(delta);
            }
            case SELL_TO_SHOP -> {
                Map<String, Long> want = new HashMap<>();
                want.merge(s.payTemplate.kind(), n * s.price, Long::sum);
                want.merge(s.sellTemplate.kind(), -n * s.amount, Long::sum);
                want.values().removeIf(v -> v == 0);
                yield want.equals(delta);
            }
            case STOCK_IN, TILL_IN, SETUP -> delta.values().stream().allMatch(v -> v < 0) && delta.size() <= 1;
            case STOCK_OUT, TILL_OUT, CLOSE, COLLECT_LOST, BREAK_EMPTY -> delta.values().stream().allMatch(v -> v > 0);
            default -> false;
        };
    }

    private void revert(PlayerPort p, Stack[] before, long k) {
        try {
            Stack[] now = p.storage();
            for (int i = 0; i < before.length; i++)
                if (now[i] == null ? before[i] != null : !now[i].equals(before[i])) p.set(i, before[i]);
            p.setPseq(k);
        } catch (RuntimeException e) {
            failHard("could not revert a player: " + e);
        }
    }

    /** Older entries keep only their metadata (only the newest may ever be restored): the file stays small. */
    private static void thin(ShopState s) {
        for (int i = 0; i < s.journal.size() - 1; i++) {
            Entry e = s.journal.get(i);
            if (e.before() != null) s.journal.set(i, new Entry(e.realm(), e.player(), e.pseq(), null, e.confirmed(), e.op(), e.at()));
        }
    }

    private void setUp(ShopState n, Setup su, PlayerPort p) {
        n.ended = false;
        n.owner = p.id();
        n.ownerName = su.ownerName();
        n.kind = su.kind();
        n.world = su.world(); n.x = su.x(); n.y = su.y(); n.z = su.z(); n.bodyType = su.bodyType();
        n.sellTemplate = su.sell() == null ? null : su.sell().withCount(1);
        n.payTemplate = su.pay().withCount(1);
        n.amount = su.amount();
        n.price = su.price();
        n.showLocation = su.showLocation();
        n.createdAt = clock.getAsLong();
    }

    private boolean tooBig(Stack s) {
        return s != null && s.one() != null && s.one().length > cfg.maxStackBytes();
    }

    private boolean stockInAllowed(ShopState s, Stack[] player, int slot) {
        if (slot < 0 || slot >= player.length || player[slot] == null) return true;   // the planner explains
        if (tooBig(player[slot])) return false;
        return bytes(s) + (long) player[slot].one().length <= cfg.maxShopBytes();
    }

    /** Roughly what a shop's contents weigh on disk (one copy of every slot's bytes). */
    public static long bytes(ShopState s) {
        long n = 0;
        for (Stack[] a : new Stack[][]{s.stock, s.till}) for (Stack x : a) if (x != null && x.one() != null) n += x.one().length;
        return n;
    }

    /** Live shops of this owner in this world group (the adapter maps worlds to groups through {@code group}). */
    private long owned(UUID owner, String world) {
        String g = groupOf.apply(world);
        return shops.values().stream().filter(x -> !x.ended && owner.equals(x.owner) && groupOf.apply(x.world).equals(g)).count();
    }

    private java.util.function.Function<String, String> groupOf = w -> w;

    /** Which world group a world counts toward for the per-player limit (season vs test plot). */
    public void groups(java.util.function.Function<String, String> g) { groupOf = g; }

    public long ownedIn(UUID owner, String world) { return owned(owner, world); }

    private String newId() {
        String id;
        do id = Long.toString(rnd.nextLong() & Long.MAX_VALUE, 36); while (id.isEmpty() || shops.containsKey(id));
        return id;
    }

    private String settle(PlayerPort p, Facts f, Req r, ShopState s) {
        Op op = r.op();
        if (frozen() || (s != null && shopFrozen.containsKey(s.id))) return FROZEN;
        if (op != Op.SETUP && (s == null || s.ended)) return GONE;
        if (s != null) {
            Entry e = s.newest();
            if (e != null && !e.confirmed()) return FROZEN;
        }
        if (unresolvedFor(p.id())) return FROZEN;     // red team 12-24 #2: their stamp must not move until it's decided
        if (!f.online() || !f.alive()) return NOT_NOW;
        if (!f.modeOk()) return MODE;
        if (op == Op.COLLECT_LOST) {
            if (!s.lost) return NOT_LOST;
        } else {
            if (s != null && s.lost) return GONE;
            if (!f.bodyOk()) return GONE;
            if (!f.sameWorld() || !f.inReach()) return TOO_FAR;
        }
        if (f.otherScreen()) return TAP_AGAIN;
        if (f.pendingWrite()) return ONE_MOMENT;
        if (!f.cursorEmpty()) return CURSOR;
        if (!rateOk(p.id())) return SLOW;
        if (op != Op.BREAK_EMPTY && !consume(p.id(), r.nonce(), op == Op.SETUP ? "setup" : s.id)) return STALE;
        boolean owner = s != null && p.id().equals(s.owner);
        if ((op == Op.BUY || op == Op.SELL_TO_SHOP) && owner) return OWN;
        if (op != Op.BUY && op != Op.SELL_TO_SHOP && op != Op.SETUP && !owner) return NOT_YOURS;
        if ((op == Op.BUY || op == Op.SELL_TO_SHOP) && r.termsRev() != s.termsRev) return ShopRules.PRICE_CHANGED;
        if (thisTick >= cfg.perTick()) return ONE_MOMENT;
        thisTick++;
        return null;
    }

    private String ledgerLine(Op op, PlayerPort p, ShopState before, ShopState after, long n, long pseq) {
        Map<String, Long> b = before.tally(), a = after.tally();
        Map<String, Long> d = new java.util.TreeMap<>();
        a.forEach((k, v) -> d.merge(k, v, Long::sum));
        b.forEach((k, v) -> d.merge(k, -v, Long::sum));
        d.values().removeIf(v -> v == 0);
        return clock.getAsLong() + " " + op + " shop=" + after.id + " player=" + p.id() + " pseq=" + pseq + " n=" + n
                + " shopDelta=" + d + " wc=" + after.writeCounter;
    }

    // ------------------------------------------------------------------ writes that move no player items
    /** The one writer for non-transaction changes (settings, feed, arriving → stock, lost, recovery). */
    private boolean write(ShopState next, ShopState current) { return write(next, current, () -> {}); }

    private boolean write(ShopState next, ShopState current, Runnable temp) {
        if (needsRecovery) return false;
        next.writeCounter = (current == null ? next.writeCounter : current.writeCounter) + 1;
        try {
            disk.write(next, temp);
        } catch (IOException | RuntimeException e) {
            failHard("shop file write failed (" + next.id + "): " + e);
            return false;
        }
        shops.put(next.id, next);
        confirmUnwritten.remove(next.id);
        return true;
    }

    private Outcome settings(PlayerPort p, Facts f, Req r) {
        ShopState s = shops.get(r.shopId());
        if (frozen() || (s != null && shopFrozen.containsKey(s.id))) return Outcome.no(FROZEN, s);
        if (s == null || s.ended) return Outcome.no(GONE, s);
        Entry e = s.newest();
        if (e != null && !e.confirmed()) return Outcome.no(FROZEN, s);
        if (!f.online()) return Outcome.no(NOT_NOW, s);
        if (!p.id().equals(s.owner)) return Outcome.no(NOT_YOURS, s);
        if (!rateOk(p.id())) return Outcome.no(SLOW, s);
        if (!consume(p.id(), r.nonce(), s.id)) return Outcome.no(STALE, s);
        Settings st = r.settings();
        if (st == null) return Outcome.no(ERROR, s);
        ShopState n = s.copy();
        if (st.amount() != null || st.price() != null) {
            long am = st.amount() == null ? s.amount : st.amount(), pr = st.price() == null ? s.price : st.price();
            if (!ShopRules.termsOk(am, pr, s.sellTemplate, s.payTemplate, cfg.stacksCap())) return Outcome.no(ShopRules.BAD_TERMS, s);
            if (am != s.amount || pr != s.price) { n.amount = am; n.price = pr; n.termsRev++; }
        }
        if (st.listed() != null) n.listed = st.listed();
        if (st.paused() != null) n.paused = st.paused();
        if (st.showLocation() != null) n.showLocation = st.showLocation();
        if (st.listingId() != null) {
            Listing l = null;
            for (Listing x : s.listings.values()) if (x.id().equals(st.listingId())) l = x;
            if (l == null) return Outcome.no(ShopRules.LISTING_GONE, s);
            Stack pay = st.listingPay() == null ? l.pay() : st.listingPay().withCount(1);
            long price = st.listingPrice() == null ? l.price() : st.listingPrice();
            if (tooBig(pay) || !ShopRules.termsOk(1, price, null, pay, cfg.stacksCap())) return Outcome.no(ShopRules.BAD_TERMS, s);
            n.listings.put(l.slot(), new Listing(l.id(), l.slot(), pay, price, l.rev() + 1));
        }
        if (!write(n, s)) return Outcome.no(FROZEN, s);
        events.changed(n);
        return new Outcome(true, DONE, 0, n);
    }

    /** The body is gone (stale check): the shop turns lost; its contents wait for "collect". */
    public boolean markLost(String id) {
        ShopState s = shops.get(id);
        if (s == null || s.ended || s.lost || frozen(id)) return false;
        ShopState n = s.copy();
        n.lost = true;
        if (!write(n, s)) return false;
        events.changed(n);
        return true;
    }

    /**
     * The owner of the base around it sends a shop back: it is lost like one whose chest is gone, in one write, with
     * everything in it waiting for its owner's "collect". Refused while anything about it is open: frozen, a trade whose
     * journal entry isn't confirmed. Items a hopper pushed in just before stay in it and become stock as always.
     */
    public boolean evict(String id, UUID by) {
        ShopState s = shops.get(id);
        if (s == null || s.ended || s.lost || frozen(id)) return false;
        Entry e = s.newest();
        if (e != null && !e.confirmed()) return false;
        ShopState n = s.copy();
        n.lost = true;
        n.evicted = true;
        n.tellOwner = true;
        if (!write(n, s, () -> hook(Point.FILE_TEMP))) return false;
        hook(Point.FILE_WRITTEN);
        events.ledger(clock.getAsLong() + " EVICT shop=" + id + " owner=" + s.owner + " by=" + by + " at=" + s.key()
                + " holds=" + new java.util.TreeMap<>(n.tally()) + " wc=" + n.writeCounter);
        events.changed(n);
        return true;
    }

    /** Evicted, its owner not told yet, and it could be written down now that they were (no backup, nothing open). */
    public boolean canTell(String id) {
        ShopState s = shops.get(id);
        if (s == null || !s.tellOwner || frozen(id)) return false;
        Entry e = s.newest();
        return e == null || e.confirmed();
    }

    /** They were told. After the line, never before it: a crash in between says it twice, it is never lost. */
    public boolean told(String id) {
        if (!canTell(id)) return false;
        ShopState s = shops.get(id);
        ShopState n = s.copy();
        n.tellOwner = false;
        if (!write(n, s)) return false;
        events.changed(n);
        return true;
    }

    // ------------------------------------------------------------------ hopper feed (plan § 3.4)
    /** How many of this item a sell shop takes from a hopper/dropper right now (0 = refuse: leave it in the source). */
    public long feedRoom(String id, Stack item) {
        ShopState s = shops.get(id);
        if (s == null || s.ended || s.lost || frozen(id) || s.kind != ShopState.Kind.SELL || !item.same(s.sellTemplate)) return 0;
        Entry e = s.newest();
        if (e != null && !e.confirmed()) return 0;
        long room = ShopItems.room(s.stock, s.sellTemplate) - s.arrivingCount();
        long used = 0;
        Deque<long[]> w = feedWindow.computeIfAbsent(id, k -> new ArrayDeque<>());
        long now = clock.getAsLong();
        while (!w.isEmpty() && now - w.peekFirst()[0] >= cfg.feedWindowMs()) w.pollFirst();
        for (long[] x : w) used += x[1];
        return Math.max(0, Math.min(room, cfg.feedCap() - used));
    }

    /** Credits n items taken from a source to the shop's arriving list (one write). False = refused/failed: the
     *  caller puts the items back into the source. */
    public boolean credit(String id, Stack item, long n, String source) {
        return credit(id, item, java.util.Map.of(source, n));
    }

    /** The batched form: everything taken from every source this tick, ONE shop write (plan § 3.4). */
    public boolean credit(String id, Stack item, Map<String, Long> fromSources) {
        long n = 0;
        for (long v : fromSources.values()) { if (v <= 0) return false; n += v; }
        if (n <= 0 || n > feedRoom(id, item)) return false;
        ShopState s = shops.get(id);
        ShopState next = s.copy();
        long mark = worldSaves.getOrDefault(s.world, 0L);
        for (Map.Entry<String, Long> e : new java.util.TreeMap<>(fromSources).entrySet()) {
            long left = e.getValue();
            while (left > 0) {
                int c = (int) Math.min(left, ShopItems.cap(item));
                next.arriving.add(new ShopState.Arriving(item.withCount(c), mark, e.getKey(), clock.getAsLong()));
                left -= c;
            }
        }
        if (!write(next, s)) return false;
        feedWindow.computeIfAbsent(id, k -> new ArrayDeque<>()).addLast(new long[]{clock.getAsLong(), n});
        events.ledger(clock.getAsLong() + " ARRIVING shop=" + id + " +" + n + "x" + item.kind() + " from=" + fromSources.keySet());
        events.changed(next);
        return true;
    }

    /** A world save happened (WorldSaveEvent, counted only while the world auto-saves): arriving items become stock
     *  (what fits) once 3 saves happened since they arrived AND {@link #arrivingMinMs} passed (red team 12-24 #3: a
     *  save event doesn't mean every chunk was written; chunk writes are async and spread out). */
    public void worldSaved(String world) {
        long count = worldSaves.merge(world, 1L, Long::sum);
        if (frozen()) return;
        long now = clock.getAsLong();
        for (ShopState s : List.copyOf(shops.values())) {
            if (!s.world.equals(world) || s.arriving.isEmpty() || frozen(s.id)) continue;
            Entry e = s.newest();
            if (e != null && !e.confirmed()) continue;
            ShopState n = s.copy();
            long moved = 0;
            List<ShopState.Arriving> keep = new ArrayList<>();
            for (ShopState.Arriving a : n.arriving) {
                if (count - a.saveMark() < 3 || now - a.at() < arrivingMinMs) { keep.add(a); continue; }
                long notIn = ShopItems.put(n.stock, a.item(), a.item().count());
                moved += a.item().count() - notIn;
                if (notIn > 0) keep.add(new ShopState.Arriving(a.item().withCount((int) notIn), a.saveMark(), a.source(), a.at()));
            }
            if (moved == 0) continue;
            n.arriving = keep;
            if (write(n, s)) {
                events.ledger(clock.getAsLong() + " STOCKED shop=" + s.id + " +" + moved + " from arriving");
                events.changed(n);
            }
        }
    }

    /** Clean shutdown: every arriving item goes back to its source (the caller does that first, from this list) and
     *  the shops are written without them. Returns what was taken off. */
    public List<ShopState.Arriving> takeArrivingForShutdown(String id) {
        ShopState s = shops.get(id);
        if (s == null || s.arriving.isEmpty()) return List.of();       // (frozen shops too: red team 12-24 #9)
        List<ShopState.Arriving> out = List.copyOf(s.arriving);
        ShopState n = s.copy();
        n.arriving = new ArrayList<>();
        Entry e = s.newest();
        if (needsRecovery || (e != null && !e.confirmed())) return out;   // the file keeps them; recovery drops them
        write(n, s);
        return out;
    }

    // ------------------------------------------------------------------ recovery (plan § 4.1)
    /** What recovery needs from the server. */
    public interface Recovery {
        /** The player's saved stamp (-1 = no file); throws if the file can't be read. */
        long savedPseq(UUID player);
        boolean playerDataExists();
        boolean worldLoaded(String world);
        /** A tombstone is about to be deleted: the index must stop listing it first (false = keep the file). */
        default boolean beforeDelete(String id) { return true; }
    }

    public record Report(int confirmed, int restored, int frozen, int tombstonesDeleted, long arrivingDropped) {}

    /**
     * Recovery: onEnable before anyone can join, or on command with every shop frozen and nobody online. For each shop
     * whose newest entry is unconfirmed: realm check, then the player's saved stamp decides (≥ pseq: confirm; else
     * restore {@code before}). Arriving items are always dropped (a clean stop gave them back to their sources).
     * Idempotent.
     */
    public Report recover(Recovery env) {
        return recover(env, s -> true);
    }

    /** A world loaded after recovery ran: the shops frozen only because it wasn't loaded are decided now. Safe with
     *  players online: everyone named in their entries couldn't trade since ({@link #unresolvedFor}). */
    public Report recoverWorld(String world, Recovery env) {
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (var e : Map.copyOf(shopFrozen).entrySet()) {
            ShopState s = shops.get(e.getKey());
            if (s != null && world.equals(s.world) && e.getValue().startsWith(WORLD_NOT_LOADED)) { shopFrozen.remove(e.getKey()); ids.add(e.getKey()); }
        }
        if (ids.isEmpty()) return new Report(0, 0, 0, 0, 0);
        return recover(env, s -> ids.contains(s.id));
    }

    private Report recover(Recovery env, java.util.function.Predicate<ShopState> which) {
        int conf = 0, rest = 0, fro = 0, del = 0;
        long dropped = 0;
        for (ShopState s : List.copyOf(shops.values())) {
            if (!which.test(s)) continue;
            if (shopFrozen.containsKey(s.id)) { fro++; continue; }
            Entry e = s.newest();
            boolean anomaly = false;
            for (int i = 0; i < s.journal.size() - 1; i++) if (!s.journal.get(i).confirmed()) anomaly = true;
            if (anomaly) { freezeShop(s.id, "an older journal entry is unconfirmed (an op must look)"); fro++; continue; }
            ShopState n = s.copy();
            boolean change = false;
            if (e != null && !e.confirmed()) {
                if (!realm.equals(e.realm()) || !env.playerDataExists()) {
                    freezeShop(s.id, "realm mismatch or player data missing (entry realm " + e.realm() + ", now " + realm + ")");
                    fro++;
                    continue;
                }
                if (!env.worldLoaded(s.world)) {
                    freezeShop(s.id, WORLD_NOT_LOADED + s.world + " (decided when it loads)");
                    fro++;
                    continue;
                }
                long saved;
                try {
                    saved = env.savedPseq(e.player());
                } catch (RuntimeException ex) {
                    freezeShop(s.id, "the player's file can't be read: " + ex.getMessage());
                    fro++;
                    continue;
                }
                List<Entry> j = n.journal;
                if (saved >= e.pseq()) {
                    j.set(j.size() - 1, e.confirm());
                    conf++;
                    events.ledger(clock.getAsLong() + " RECOVERY-CONFIRM shop=" + s.id + " player=" + e.player() + " pseq=" + e.pseq());
                } else {
                    n.restore(e.before());
                    j.set(j.size() - 1, new Entry(e.realm(), e.player(), e.pseq(), e.before(), true, "restored:" + e.op(), e.at()));
                    rest++;
                    events.ledger(clock.getAsLong() + " RECOVERY-RESTORE shop=" + s.id + " player=" + e.player() + " pseq=" + e.pseq() + " saved=" + saved);
                }
                change = true;
            }
            if (!n.arriving.isEmpty()) {
                dropped += n.arrivingCount();
                events.ledger(clock.getAsLong() + " RECOVERY-DROP-ARRIVING shop=" + s.id + " " + n.arrivingCount());
                n.arriving = new ArrayList<>();
                change = true;
            }
            if (n.ended && !n.holdsAnything()) {
                if (s.tombstoneSeen && !change) {
                    try {
                        if (!env.beforeDelete(s.id)) continue;    // red team 12-24 #7: the index first
                        disk.delete(s.id);
                        shops.remove(s.id);
                        del++;
                    } catch (IOException ex) {
                        events.alert("could not delete tombstone " + s.id + ": " + ex);
                    }
                    continue;
                }
                if (!n.tombstoneSeen) { n.tombstoneSeen = true; change = true; }
            }
            if (change) {
                boolean was = needsRecovery;
                needsRecovery = false;            // recovery's own writes go through
                if (!write(n, s)) { fro++; needsRecovery = true; continue; }   // write() froze everything (failHard): the next recovery retries
                needsRecovery = was;
            }
        }
        return new Report(conf, rest, fro, del, dropped);
    }

    /** After a successful command recovery (every shop resolved), the hard freeze may lift. */
    public boolean clearRecovery() {
        for (ShopState s : shops.values()) {
            Entry e = s.newest();
            if (e != null && !e.confirmed() && !shopFrozen.containsKey(s.id)) return false;
        }
        needsRecovery = false;
        frozen.remove("needs-recovery");
        return true;
    }

    /** Drops every in-memory shop (command recovery reloads the files). */
    public void clear() {
        shops.clear();
        shopFrozen.clear();
    }

    public String realm() { return realm; }
}
