package fun.cuzzilla.smp.polish.core;

import fun.cuzzilla.smp.polish.core.ShopItems.Stack;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

/**
 * Who has which TVs standing, and every change of that together with the builder's items (putting one up, making it
 * bigger, taking it down). The record says what stands; the blocks in the world only follow it.
 * <p>
 * Exactly once, whenever the server dies: the same order of steps as {@link BaseBook} (its comment says why): the player
 * in memory with their counter → the file, the record before beside the new one → the player's own file, saved and read
 * back. After a crash the counter in the player's file decides which of the two records is true.
 */
public final class TvBook {
    /** Who may choose what plays: the builder always; besides them their friends, nobody, or anyone. */
    public enum Who { FRIENDS, ME, ANYONE }

    /** {@code spot} null: somebody broke it, and it is on its way back to its builder. {@code voting}: viewers may vote to skip. */
    public record Tv(String id, TvSpot spot, int tier, Who who, boolean voting) {
        public Tv(String id, TvSpot spot, int tier, Who who) { this(id, spot, tier, who, true); }
        public Tv with(TvSpot s, int t) { return new Tv(id, s, t, who, voting); }
        public Tv with(Who w) { return new Tv(id, spot, tier, w, voting); }
        public Tv voting(boolean on) { return new Tv(id, spot, tier, who, on); }
    }

    public record Journal(long pseq, List<Tv> before, String op) {
        public Journal { before = List.copyOf(before); }
    }

    public record Rec(String name, List<Tv> tvs, Journal journal) {
        public static final Rec NONE = new Rec("", List.of(), null);
        public Rec { tvs = List.copyOf(tvs); }
        public Rec withName(String n) { return new Rec(n, tvs, journal); }
        Rec withJournal(Journal j) { return new Rec(name, tvs, j); }
        Rec withTvs(List<Tv> l) { return new Rec(name, l, journal); }

        public Rec plus(Tv t) {
            List<Tv> l = new ArrayList<>(tvs);
            l.add(t);
            return withTvs(l);
        }

        public Rec minus(String id) { return withTvs(tvs.stream().filter(t -> !t.id().equals(id)).toList()); }

        public Rec change(String id, UnaryOperator<Tv> to) {
            return withTvs(tvs.stream().map(t -> t.id().equals(id) ? to.apply(t) : t).toList());
        }

        public List<Tv> standing() { return tvs.stream().filter(t -> t.spot() != null).toList(); }

        public Tv tv(String id) { return tvs.stream().filter(t -> t.id().equals(id)).findFirst().orElse(null); }
    }

    /** The one file. All or nothing: a write that throws left the old file. */
    public interface Disk { void write(Map<UUID, Rec> all) throws IOException; }

    /** The saved counter of a player: -1 = no file; throws when it can't be read. */
    public interface Saved { long pseq(UUID u); }

    public enum Point { APPLIED, WRITTEN, SAVED, DONE }
    public enum Result { OK, HELD, FAILED }

    private final Disk disk;
    private final Consumer<String> alert;
    private final Map<UUID, Rec> recs = new LinkedHashMap<>();
    private long version;
    private final Map<UUID, Rec> held = new HashMap<>();
    private Point crashAt;
    private Runnable crash;
    private boolean confirmations;

    public TvBook(Disk disk, Consumer<String> alert) {
        this.disk = disk;
        this.alert = alert;
    }

    public Rec get(UUID u) { return recs.getOrDefault(u, Rec.NONE); }
    /** Another number after every change of a record: what was worked out from them holds while it stays the same. */
    public long version() { return version; }
    public Map<UUID, Rec> all() { return java.util.Collections.unmodifiableMap(recs); }
    public boolean held(UUID u) { return held.containsKey(u); }

    /** Test hook: at this point of the next change with items, run this. */
    public void crashAt(Point p, Runnable r) {
        crashAt = p;
        crash = r;
    }

    private void hook(Point p) {
        if (crashAt != p) return;
        Runnable r = crash;
        crashAt = null;
        crash = null;
        r.run();
    }

    private void put(UUID u, Rec r) {
        version++;
        if (r == null || r.tvs().isEmpty() && r.journal() == null) recs.remove(u);
        else recs.put(u, r);
    }

    private void write() throws IOException {
        Map<UUID, Rec> out = new LinkedHashMap<>(recs);
        out.putAll(held);
        disk.write(out);
        confirmations = false;
    }

    /** A change without items. False: nothing changed. */
    public boolean change(UUID u, UnaryOperator<Rec> to) {
        if (held(u)) return false;
        Rec was = recs.get(u);
        put(u, to.apply(get(u)).withJournal(null));
        try {
            write();
            return true;
        } catch (IOException | RuntimeException e) {
            put(u, was);
            alert.accept("tvs: could not write a change: " + e);
            return false;
        }
    }

    /** A change together with the player's 36 slots ({@code after} = all of them as they will be). */
    public Result commit(ShopTxn.PlayerPort p, Stack[] after, UnaryOperator<Rec> to, String op) {
        UUID u = p.id();
        if (held(u)) return Result.HELD;
        Rec was = get(u), next = to.apply(was).withJournal(null);
        Stack[] before = p.storage();
        long k = p.pseq();
        try {
            p.setPseq(k + 1);
            set(p, before, after);
            if (!ShopItems.sameSlots(p.storage(), after)) throw new IllegalStateException("the slots aren't what was put there");
        } catch (RuntimeException e) {
            revert(p, before, k);
            alert.accept("tvs: " + op + " undone: " + e);
            return Result.FAILED;
        }
        hook(Point.APPLIED);
        Rec open = next.withJournal(new Journal(k + 1, was.tvs(), op));
        put(u, open);
        try {
            write();
        } catch (IOException | RuntimeException e) {
            put(u, was);
            revert(p, before, k);
            alert.accept("tvs: could not write " + op + ": " + e);
            return Result.FAILED;
        }
        hook(Point.WRITTEN);
        long back;
        try {
            p.save();
            hook(Point.SAVED);
            back = p.savedPseq();
        } catch (RuntimeException e) {
            back = Long.MIN_VALUE;
        }
        if (back != k + 1) {
            put(u, was);
            held.put(u, open);
            revert(p, before, k);
            alert.accept("tvs: the save of a player did not land (" + op + "): their TVs are on hold until one does");
            settle(p);
            return held(u) ? Result.HELD : Result.FAILED;
        }
        put(u, next);
        confirmations = true;
        hook(Point.DONE);
        return Result.OK;
    }

    private static void set(ShopTxn.PlayerPort p, Stack[] from, Stack[] to) {
        for (int i = 0; i < from.length; i++)
            if (from[i] == null ? to[i] != null : !from[i].equals(to[i])) p.set(i, to[i]);
    }

    private void revert(ShopTxn.PlayerPort p, Stack[] before, long k) {
        try {
            set(p, p.storage(), before);
            p.setPseq(k);
        } catch (RuntimeException e) {
            alert.accept("tvs: could not put a player's items back: " + e);
        }
    }

    private static Rec before(Rec open) { return new Rec(open.name(), open.journal().before(), null); }

    /** A held record and its player (online): a save that lands settles it. True when nothing is held (any more). */
    public boolean settle(ShopTxn.PlayerPort p) {
        UUID u = p.id();
        Rec open = held.get(u);
        if (open == null) return true;
        long mine = p.pseq(), saved;
        try {
            p.save();
            saved = p.savedPseq();
        } catch (RuntimeException e) {
            return false;
        }
        if (saved != mine) return false;
        Rec was = recs.get(u);
        put(u, saved >= open.journal().pseq() ? open.withJournal(null) : before(open));
        held.remove(u);
        try {
            write();
            return true;
        } catch (IOException | RuntimeException e) {
            put(u, was);
            held.put(u, open);
            alert.accept("tvs: could not write a settled record: " + e);
            return false;
        }
    }

    /** At the start, before anyone can join. Returns how many open changes were kept, undone and held. */
    public int[] load(Map<UUID, Rec> fromDisk, Saved saved) {
        int[] n = new int[3];
        version++;
        recs.clear();
        held.clear();
        for (var e : fromDisk.entrySet()) {
            Rec r = e.getValue();
            if (r.journal() == null) { put(e.getKey(), r); continue; }
            long s;
            try {
                s = saved.pseq(e.getKey());
            } catch (RuntimeException ex) {
                put(e.getKey(), before(r));
                held.put(e.getKey(), r);
                n[2]++;
                alert.accept("tvs: a player's file can't be read (" + ex.getMessage() + "): their TVs are on hold until they're back");
                continue;
            }
            boolean kept = s >= r.journal().pseq();
            put(e.getKey(), kept ? r.withJournal(null) : before(r));
            n[kept ? 0 : 1]++;
        }
        if (n[0] + n[1] > 0) confirmations = true;
        flush();
        return n;
    }

    /** Settled changes whose file still carries the record before them: written without it. */
    public void flush() {
        if (!confirmations) return;
        try {
            write();
        } catch (IOException | RuntimeException e) {
            alert.accept("tvs: could not write: " + e);
        }
    }

    /** The slots without the whole price; null = something is missing. The held slot is used up first. */
    public static Stack[] pay(Stack[] slots, List<Stack> price, int heldSlot) {
        Stack[] a = slots;
        for (Stack s : price) if ((a = BaseBook.without(a, s, s.count(), heldSlot)) == null) return null;
        return a;
    }
}
