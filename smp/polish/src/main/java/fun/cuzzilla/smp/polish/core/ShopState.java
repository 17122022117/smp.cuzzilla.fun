package fun.cuzzilla.smp.polish.core;

import fun.cuzzilla.smp.polish.core.ShopItems.Stack;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * One chest shop as stored in its own file (docs/CHEST-SHOPS-PLAN.md § 2, § 6). The stock, the till and the shop's
 * sign live here, never in the body block. Mutable, but only {@link ShopTxn} changes a live one (on a copy, swapped in
 * after the write); {@link #copy} is deep.
 */
public final class ShopState {
    public static final int SLOTS = 54;
    public static final int JOURNAL_KEEP = 8;

    public enum Kind { SELL, BUY, SHOWCASE }

    /** One showcase listing: the stock slot it sells, its price (pay item + count) and its revision. */
    public record Listing(String id, int slot, Stack pay, long price, int rev) {}

    /** Items fed in by a hopper/dropper that aren't stock yet: they become stock at the second world save after
     *  {@code saveMark} (the world's save counter when they arrived). Recovery drops them (plan § 3.4); a clean stop
     *  gives them back to {@code source} ("world:x:y:z", the hopper/dropper they came from). */
    /** Items a hopper pushed: not stock until enough world saves AND enough time passed (red team 12-24 #3). {@code at}
     *  = arrival time (ms; 0 = unknown, old files). */
    public record Arriving(Stack item, long saveMark, String source, long at) {
        public Arriving(Stack item, long saveMark, String source) { this(item, saveMark, source, 0); }
    }

    /** What a transaction changed, as it was before: restored by recovery when the player's file doesn't have it. */
    public record Snapshot(boolean ended, Stack[] stock, Stack[] till, Stack sign, Map<Integer, Listing> listings) {
        public Snapshot {
            stock = ShopItems.copy(stock);
            till = ShopItems.copy(till);
            listings = Map.copyOf(listings);
        }
    }

    /** One journal entry (plan § 4 step 5): the realm, the player, their stamp (pseq) and the shop before. */
    public record Entry(String realm, UUID player, long pseq, Snapshot before, boolean confirmed, String op, long at) {
        public Entry confirm() { return new Entry(realm, player, pseq, before, true, op, at); }
    }

    public String id;
    public UUID owner;
    public String ownerName;
    public Kind kind;
    public String world;
    public int x, y, z;
    public String bodyType;
    public Stack sellTemplate;          // 1-count; null for a showcase
    public Stack payTemplate;           // 1-count; a showcase's default price item
    public long amount, price;          // per sale (a showcase: the default price of new listings)
    public int termsRev = 1;
    public Stack[] stock = new Stack[SLOTS];
    public Stack[] till = new Stack[SLOTS];
    public Stack sign;                  // the Shop Sign the shop was set up with; null once it went back
    public Map<Integer, Listing> listings = new LinkedHashMap<>();
    public boolean listed = true, paused, showLocation = true;
    public List<Arriving> arriving = new ArrayList<>();
    public long writeCounter;
    public List<Entry> journal = new ArrayList<>();
    public boolean ended;               // a tombstone: empty, kept for its journal (plan § 4.3)
    public boolean lost;                // the body is gone (plan § 3.8): contents wait in "My shops → collect"
    public boolean evicted;             // lost because the owner of the base it stood in sent it back
    public boolean tellOwner;           // evicted, and its owner hasn't been told yet: cleared once they have been
    public boolean tombstoneSeen;       // a confirmed tombstone seen by one recovery: the next one deletes it
    public long sales, itemsSold, itemsBought;
    public long createdAt;

    public ShopState copy() {
        ShopState s = new ShopState();
        s.id = id; s.owner = owner; s.ownerName = ownerName; s.kind = kind;
        s.world = world; s.x = x; s.y = y; s.z = z; s.bodyType = bodyType;
        s.sellTemplate = sellTemplate; s.payTemplate = payTemplate;
        s.amount = amount; s.price = price; s.termsRev = termsRev;
        s.stock = ShopItems.copy(stock); s.till = ShopItems.copy(till); s.sign = sign;
        s.listings = new LinkedHashMap<>(listings);
        s.listed = listed; s.paused = paused; s.showLocation = showLocation;
        s.arriving = new ArrayList<>(arriving);
        s.writeCounter = writeCounter;
        s.journal = new ArrayList<>(journal);
        s.ended = ended; s.lost = lost; s.evicted = evicted; s.tellOwner = tellOwner; s.tombstoneSeen = tombstoneSeen;
        s.sales = sales; s.itemsSold = itemsSold; s.itemsBought = itemsBought;
        s.createdAt = createdAt;
        return s;
    }

    public Snapshot snapshot() {
        return new Snapshot(ended, stock, till, sign, listings);
    }

    public void restore(Snapshot b) {
        ended = b.ended();
        stock = ShopItems.copy(b.stock());
        till = ShopItems.copy(b.till());
        sign = b.sign();
        listings = new LinkedHashMap<>(b.listings());
    }

    /** The newest journal entry, or null. */
    public Entry newest() {
        return journal.isEmpty() ? null : journal.get(journal.size() - 1);
    }

    /** Adds an entry, keeping the last {@link #JOURNAL_KEEP}. */
    public void append(Entry e) {
        journal.add(e);
        while (journal.size() > JOURNAL_KEEP) journal.remove(0);
    }

    /** Stock + till + sign + arriving: does the shop hold anything at all? */
    public boolean holdsAnything() {
        return !ShopItems.empty(stock) || !ShopItems.empty(till) || sign != null || !arriving.isEmpty();
    }

    public long arrivingCount() {
        long n = 0;
        for (Arriving a : arriving) n += a.item().count();
        return n;
    }

    /** Every item the shop holds, by kind (stock + till + sign + arriving): the audit and the ledger. */
    public Map<String, Long> tally() {
        Stack[] arr = new Stack[arriving.size()];
        for (int i = 0; i < arr.length; i++) arr[i] = arriving.get(i).item();
        return ShopItems.tally(stock, till, new Stack[]{sign}, arr);
    }

    public String key() {
        return world + ":" + x + ":" + y + ":" + z;
    }
}
