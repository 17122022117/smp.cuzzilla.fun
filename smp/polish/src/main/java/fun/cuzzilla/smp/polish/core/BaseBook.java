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
 * Bases: who has one, what is still owed to whom (a fallen base block, a mailbox that was sent back), and every change of
 * that together with a player's items. Pure: the player and the disk come in through ports, like the chest shops'.
 * <p>
 * Nothing is lost or doubled, whenever the server dies. A change that moves items goes in this order: the player in memory
 * (a counter in their data first, then the slots) → the file, with the record as it was before beside the new one → the
 * player's own file, saved and its counter read back. After a crash the counter in the player's file decides: it has the
 * change (the new record stands) or it doesn't (the old one comes back). When the read-back fails with the server still
 * running, the player is put back as they were and the record is held: nothing moves on it until a save of that player
 * works again and settles it.
 */
public final class BaseBook {
    public record Base(String world, int x, int y, int z, int level, long since) {
        public String key() { return world + ":" + x + ":" + y + ":" + z; }
        public Base withLevel(int l) { return new Base(world, x, y, z, l, since); }
    }

    /** CHARGE: the breach charge of a raid that runs: not ready until it is known that the raid can't be finished. TURRET: {@code level} rounds are in it.
     *  ROUNDS: {@code level} of them on their way into a friend's turret; they come back unless the turret took them in the next write. */
    public enum Kind { BASE, MAILBOX, CHARGE, ALARM, TURRET, ROUNDS }

    /**
     * An item on its way back to its owner. {@code ready} is false only while a mailbox that is being sent back still
     * stands: whether it still does after a crash decides if anything is owed.
     */
    public record Owed(String id, Kind kind, int level, String box, boolean ready) {
        public Owed confirmed() { return new Owed(id, kind, level, box, true); }
    }

    /** The change that isn't known to be in the player's file yet: their counter once it is, and the record before. */
    public record Journal(long pseq, Rec before, String op) {}

    /** {@code news}: message ids the player still has to hear (a raid while they were away...), oldest first. {@code kept}: what a newer version wrote here. */
    public record Rec(String name, Base base, List<Owed> owed, long noBaseUntil, List<String> news, BaseShield shield, Alarm alarm, Turrets turrets, BaseKept kept, Journal journal) {
        public static final int NEWS_KEEP = 10;
        public static final Rec NONE = new Rec("", null, List.of(), 0, List.of(), null);

        public Rec(String name, Base base, List<Owed> owed, long noBaseUntil, List<String> news, Journal journal) {
            this(name, base, owed, noBaseUntil, news, BaseShield.NONE, Alarm.NONE, Turrets.NONE, BaseKept.NONE, journal);
        }

        public Rec {
            owed = List.copyOf(owed);
            news = List.copyOf(news.size() > NEWS_KEEP ? news.subList(news.size() - NEWS_KEEP, news.size()) : news);
        }

        public Rec withName(String n) { return new Rec(n, base, owed, noBaseUntil, news, shield, alarm, turrets, kept, journal); }
        public Rec withBase(Base b) { return new Rec(name, b, owed, noBaseUntil, news, shield, alarm, turrets, b != null && base != null && b.since() == base.since() ? kept : kept.withoutBase(), journal); }
        public Rec withOwed(List<Owed> o) { return new Rec(name, base, o, noBaseUntil, news, shield, alarm, turrets, kept, journal); }
        public Rec withNoBaseUntil(long t) { return new Rec(name, base, owed, t, news, shield, alarm, turrets, kept, journal); }
        public Rec withNews(List<String> n) { return new Rec(name, base, owed, noBaseUntil, n, shield, alarm, turrets, kept, journal); }
        public Rec withShield(BaseShield s) { return new Rec(name, base, owed, noBaseUntil, news, s, alarm, turrets, kept, journal); }
        public Rec withAlarm(Alarm a) { return new Rec(name, base, owed, noBaseUntil, news, shield, a, turrets, kept, journal); }
        public Rec withTurrets(Turrets t) { return new Rec(name, base, owed, noBaseUntil, news, shield, alarm, t, kept, journal); }
        public Rec withKept(BaseKept k) { return new Rec(name, base, owed, noBaseUntil, news, shield, alarm, turrets, k, journal); }
        Rec withJournal(Journal j) { return new Rec(name, base, owed, noBaseUntil, news, shield, alarm, turrets, kept, j); }

        public Rec plus(Owed o) {
            List<Owed> l = new ArrayList<>(owed);
            l.add(o);
            return withOwed(l);
        }

        public Rec minus(String id) { return withOwed(owed.stream().filter(o -> !o.id().equals(id)).toList()); }

        public Rec tell(String what) {
            List<String> l = new ArrayList<>(news);
            l.add(what);
            return withNews(l);
        }

        boolean empty() { return base == null && owed.isEmpty() && noBaseUntil == 0 && news.isEmpty() && journal == null && shield.equals(BaseShield.NONE) && alarm.equals(Alarm.NONE) && turrets.equals(Turrets.NONE) && kept.equals(BaseKept.NONE); }
    }

    /** The one file with every record. All or nothing: a write that throws left the old file. */
    public interface Disk {
        void write(Map<UUID, Rec> all) throws IOException;
    }

    /** Where a test lets the server die. */
    public enum Point { APPLIED, WRITTEN, SAVED, DONE }

    public enum Result { OK, HELD, FAILED }

    private final Disk disk;
    private final Consumer<String> alert;
    private final Map<UUID, Rec> recs = new LinkedHashMap<>();
    /** Records nobody may touch until the player's file settles them, as the file has them (with their journal). */
    private final Map<UUID, Rec> held = new HashMap<>();
    private Point crashAt;
    private Runnable crash;
    private boolean confirmations;

    public BaseBook(Disk disk, Consumer<String> alert) {
        this.disk = disk;
        this.alert = alert;
    }

    public Rec get(UUID u) { return recs.getOrDefault(u, Rec.NONE); }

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

    /** Everything as it should be on disk now. */
    private void write() throws IOException {
        Map<UUID, Rec> out = new LinkedHashMap<>(recs);
        out.putAll(held);
        out.values().removeIf(Rec::empty);
        disk.write(out);
        confirmations = false;
    }

    /** A change without items. False: nothing changed (the record is held, or the disk refused). */
    public boolean change(UUID u, UnaryOperator<Rec> to) {
        if (held(u)) return false;
        Rec was = recs.get(u);
        put(u, to.apply(get(u)).withJournal(null));
        try {
            write();
            return true;
        } catch (IOException | RuntimeException e) {
            put(u, was);
            alert.accept("bases: could not write a change: " + e);
            return false;
        }
    }

    /** Several records in one write: all of it or none (a raid's end touches the owner and the raider who started it). */
    public boolean change(Map<UUID, UnaryOperator<Rec>> all) {
        for (UUID u : all.keySet()) if (held(u)) return false;
        Map<UUID, Rec> was = new LinkedHashMap<>();
        for (var e : all.entrySet()) {
            was.put(e.getKey(), recs.get(e.getKey()));
            put(e.getKey(), e.getValue().apply(get(e.getKey())).withJournal(null));
        }
        try {
            write();
            return true;
        } catch (IOException | RuntimeException e) {
            was.forEach(this::put);
            alert.accept("bases: could not write a change: " + e);
            return false;
        }
    }

    private void put(UUID u, Rec r) {
        if (r == null || r.empty()) recs.remove(u);
        else recs.put(u, r);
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
            alert.accept("bases: " + op + " undone: " + e);
            return Result.FAILED;
        }
        hook(Point.APPLIED);
        Rec open = next.withJournal(new Journal(k + 1, was.withJournal(null), op));
        put(u, open);
        try {
            write();
        } catch (IOException | RuntimeException e) {
            put(u, was);
            revert(p, before, k);
            alert.accept("bases: could not write " + op + ": " + e);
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
            alert.accept("bases: the save of a player did not land (" + op + "): their base is on hold until one does");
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
            alert.accept("bases: could not put a player's items back: " + e);
        }
    }

    /**
     * A held record and its player (online): once their file holds what they have in memory, the counter decides which of
     * the two records it is. True when nothing is held (any more).
     */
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
        return decide(u, open, saved);
    }

    private boolean decide(UUID u, Rec open, long saved) {
        Rec was = recs.get(u);
        put(u, saved >= open.journal().pseq() ? open.withJournal(null) : open.journal().before());
        held.remove(u);
        try {
            write();
            return true;
        } catch (IOException | RuntimeException e) {
            put(u, was);
            held.put(u, open);
            alert.accept("bases: could not write a settled record: " + e);
            return false;
        }
    }

    /** The saved counter of a player: -1 = no file; throws when it can't be read. */
    public interface Saved {
        long pseq(UUID u);
    }

    /** At the start, before anyone can join. Returns how many open changes were kept, undone and held. */
    public int[] load(Map<UUID, Rec> fromDisk, Saved saved) {
        int[] n = new int[3];
        recs.clear();
        held.clear();
        for (var e : fromDisk.entrySet()) {
            Rec r = e.getValue();
            Journal j = r.journal();
            if (j == null) { put(e.getKey(), r); continue; }
            long s;
            try {
                s = saved.pseq(e.getKey());
            } catch (RuntimeException ex) {
                put(e.getKey(), j.before());
                held.put(e.getKey(), r);
                n[2]++;
                alert.accept("bases: a player's file can't be read (" + ex.getMessage() + "): their base is on hold until they're back");
                continue;
            }
            boolean kept = s >= j.pseq();
            put(e.getKey(), kept ? r.withJournal(null) : j.before());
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
            alert.accept("bases: could not write: " + e);
        }
    }

    // ------------------------------------------------------------------ slots

    /** The slots without {@code n} of this item, the held slot first; null = they don't have that many. */
    public static Stack[] without(Stack[] slots, Stack item, int n, int heldSlot) {
        Stack[] a = ShopItems.copy(slots);
        if (ShopItems.count(a, item.kind()) < n) return null;
        for (int k = -1; k < a.length && n > 0; k++) {
            int i = k < 0 ? heldSlot : k;
            if (i < 0 || i >= a.length || a[i] == null || !a[i].same(item)) continue;
            int t = Math.min(n, a[i].count());
            a[i] = a[i].count() == t ? null : a[i].withCount(a[i].count() - t);
            n -= t;
        }
        return a;
    }

    /** The slots with this stack added; null = no room for all of it. */
    public static Stack[] with(Stack[] slots, Stack item) {
        Stack[] a = ShopItems.copy(slots);
        return ShopItems.put(a, item, item.count()) == 0 ? a : null;
    }
}
