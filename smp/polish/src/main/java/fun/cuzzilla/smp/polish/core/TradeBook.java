package fun.cuzzilla.smp.polish.core;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * A finished trade changes two player files, and a server can die between them. This book makes it one step anyway: what each side gets is
 * written down first, in one file, and that write is the moment the trade counts.
 * <ol>
 *   <li>Each side's offer already lies in their "tray": a list in their own data, so it is in their file whenever the file is saved.
 *       Both files are saved and read back: they now hold the offers.</li>
 *   <li>The entry is written: who gets what. <b>Before this the trade never happened</b> (a crash: both trays go back to their owners),
 *       <b>from here on it has happened</b> (a crash: it is finished when each of them joins).</li>
 *   <li>Each side: the own tray is emptied, the partner's things go in (what doesn't fit goes into the tray), the counter goes up, all in
 *       the same save. The counter in the saved file says whether that side is through.</li>
 *   <li>Both are through: the entry is deleted.</li>
 * </ol>
 * Main thread only. T is an item stack; nobody changes one after handing it over.
 */
public final class TradeBook<T> {
    /** A player as the trade sees them. Everything in here is part of the player's own data and saved together. */
    public interface Port<T> {
        UUID id();
        long seq();
        void setSeq(long v);
        List<T> tray();
        void setTray(List<T> items);
        /** Into the inventory; returns what didn't fit. */
        List<T> give(List<T> items);
        /** Saves the player's file (may fail silently). */
        void save();
    }
    /** The counter in the player's saved file, read as a join reads it; -1 = no file. May throw: unreadable. */
    public interface Saved { long seq(UUID player); }
    /** All open entries at once; old or new after a crash, never half. */
    public interface Disk<T> { void write(List<Entry<T>> open) throws IOException; }

    /** seq: what the player's counter is once they are through. */
    public record Leg<T>(UUID player, long seq, List<T> gets) {
        public Leg { gets = List.copyOf(gets); }
    }
    public record Entry<T>(Leg<T> a, Leg<T> b) {
        Leg<T> of(UUID u) { return a.player().equals(u) ? a : b.player().equals(u) ? b : null; }
    }

    /** NO: nothing happened, the offers are still in the trays. YES: both sides are saved. LATER: it counts, a save is still missing. */
    public enum Result { NO, YES, LATER }
    /** Where a test lets the server die. */
    public enum Point { SAVED_BEFORE, NOTED, MOVED_ONE, MOVED, SAVED_ONE, SAVED_ALL, CLOSED }

    private final Disk<T> disk;
    private final Saved saved;
    private final Consumer<String> alert;
    private final Consumer<Point> at;
    private final List<Entry<T>> open = new ArrayList<>();
    /** Sides known to be in their file, and players whose file may have changed since somebody looked: reading one isn't free. */
    private final Set<Leg<T>> through = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<UUID> look = new HashSet<>();
    private boolean told;                                       // the disk's trouble: once, until a write works again

    public TradeBook(List<Entry<T>> open, Disk<T> disk, Saved saved, Consumer<String> alert, Consumer<Point> at) {
        this.open.addAll(open);
        for (Entry<T> e : open) look.addAll(List.of(e.a().player(), e.b().player()));
        this.disk = disk;
        this.saved = saved;
        this.alert = alert;
        this.at = at;
    }

    public List<Entry<T>> open() { return List.copyOf(open); }

    /**
     * Is their own side of an earlier trade not in their file yet? Then no new one. The partner's side doesn't matter: somebody who never
     * comes back must not keep them from trading.
     */
    public boolean busy(UUID u) {
        for (Entry<T> e : open) {
            Leg<T> leg = e.of(u);
            if (leg != null && !through.contains(leg) && !landed(u, leg.seq())) return true;
        }
        return false;
    }

    /** Swaps what lies in the two trays. */
    public Result trade(Port<T> a, Port<T> b) {
        if (a.id().equals(b.id()) || busy(a.id()) || busy(b.id())) return Result.NO;
        for (Port<T> p : List.of(a, b)) {
            p.setSeq(p.seq() + 1);
            p.save();
            if (!landed(p.id(), p.seq())) return Result.NO;
        }
        at.accept(Point.SAVED_BEFORE);
        Entry<T> e = new Entry<>(new Leg<>(a.id(), a.seq() + 1, b.tray()), new Leg<>(b.id(), b.seq() + 1, a.tray()));
        open.add(e);
        try {
            disk.write(open());
        } catch (IOException | RuntimeException x) {
            // It may be on disk all the same. Counters that are already past it make such an entry count as done.
            open.remove(e);
            a.setSeq(a.seq() + 2);
            b.setSeq(b.seq() + 2);
            alert.accept("a trade was called off, its journal can't be written: " + x.getMessage());
            return Result.NO;
        }
        at.accept(Point.NOTED);
        move(a, e.a());
        at.accept(Point.MOVED_ONE);
        move(b, e.b());
        at.accept(Point.MOVED);
        a.save();
        at.accept(Point.SAVED_ONE);
        b.save();
        at.accept(Point.SAVED_ALL);
        look.addAll(List.of(a.id(), b.id()));
        close();
        at.accept(Point.CLOSED);
        return open.contains(e) ? Result.LATER : Result.YES;
    }

    private void move(Port<T> p, Leg<T> leg) {
        p.setTray(List.of());
        p.setTray(p.give(leg.gets()));
        p.setSeq(leg.seq());
    }

    /**
     * A player has joined, their data is loaded and nobody has touched it: finishes the trade a crash left open for them. What is in
     * the tray afterwards is theirs. True = something was finished.
     */
    public boolean join(Port<T> p) {
        boolean did = false;
        look.add(p.id());
        for (Entry<T> e : open()) {
            Leg<T> leg = e.of(p.id());
            if (leg == null || p.seq() >= leg.seq()) continue;
            if (p.seq() != leg.seq() - 1) {                       // (settled, not left open: they could never trade again)
                alert.accept(p.id() + " came back with a file from before a trade that has happened (an old backup?). Their half of it was not handed out: " + leg.gets());
                p.setSeq(leg.seq());
                p.save();
                continue;
            }
            move(p, leg);
            p.save();
            did = true;
        }
        close();
        return did;
    }

    /** Deletes entries whose two sides are in their files. Cheap: a file is only read after its player joined, traded or was saved. */
    public void close() {
        List<Entry<T>> done = new ArrayList<>();
        for (Entry<T> e : open) if (isThrough(e.a()) & isThrough(e.b())) done.add(e);      // (& : both are looked at)
        look.clear();
        if (done.isEmpty()) return;
        List<Entry<T>> rest = new ArrayList<>(open);
        rest.removeAll(done);
        try {
            disk.write(rest);
            open.removeAll(done);
            for (Entry<T> e : done) through.removeAll(List.of(e.a(), e.b()));
            told = false;
        } catch (IOException | RuntimeException x) {
            if (!told) alert.accept("the trade journal can't be written: " + x.getMessage());      // (the entry stays; its counters say it is done)
            told = true;
        }
    }

    /** Players whose side of an open trade is in memory but not in their file yet: save them again. */
    public boolean unsaved(Port<T> p) {
        for (Entry<T> e : open) {
            Leg<T> leg = e.of(p.id());
            if (leg == null || through.contains(leg) || p.seq() < leg.seq()) continue;
            look.add(p.id());                                    // (whoever asks saves them now, or somebody else already has)
            if (!landed(p.id(), leg.seq())) return true;
            through.add(leg);
        }
        return false;
    }

    private boolean isThrough(Leg<T> leg) {
        if (!through.contains(leg) && look.contains(leg.player()) && landed(leg.player(), leg.seq())) through.add(leg);
        return through.contains(leg);
    }

    private boolean landed(UUID u, long seq) {
        try {
            return saved.seq(u) >= seq;
        } catch (RuntimeException e) {
            return false;
        }
    }
}
