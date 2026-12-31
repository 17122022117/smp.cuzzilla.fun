package fun.cuzzilla.smp.polish.core;

import static org.junit.jupiter.api.Assertions.*;

import fun.cuzzilla.smp.polish.core.TradeBook.Entry;
import fun.cuzzilla.smp.polish.core.TradeBook.Point;
import fun.cuzzilla.smp.polish.core.TradeBook.Result;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Items are words; every word is one item. A crash throws all memory away, only files stay. */
class TradeBookTest {
    static final class Dead extends RuntimeException { }

    static final class Guy implements TradeBook.Port<String> {
        final UUID id;
        final int room;
        List<String> inv = new ArrayList<>(), tray = new ArrayList<>(), fileInv = new ArrayList<>(), fileTray = new ArrayList<>();
        long seq, fileSeq = -1;
        boolean savesFail, unreadable;
        Guy(String n, int room) { id = UUID.nameUUIDFromBytes(n.getBytes()); this.room = room; }
        @Override public UUID id() { return id; }
        @Override public long seq() { return seq; }
        @Override public void setSeq(long v) { seq = v; }
        @Override public List<String> tray() { return List.copyOf(tray); }
        @Override public void setTray(List<String> l) { tray = new ArrayList<>(l); }
        @Override public List<String> give(List<String> l) {
            List<String> rest = new ArrayList<>();
            for (String s : l) if (inv.size() < room) inv.add(s); else rest.add(s);
            return rest;
        }
        @Override public void save() {
            if (savesFail) return;
            fileInv = new ArrayList<>(inv);
            fileTray = new ArrayList<>(tray);
            fileSeq = seq;
        }
        void crash() {
            inv = new ArrayList<>(fileInv);
            tray = new ArrayList<>(fileTray);
            seq = Math.max(0, fileSeq);
        }
        void offer(int n) { for (int i = 0; i < n && !inv.isEmpty(); i++) tray.add(inv.remove(0)); }
        /** What the plugin does with a tray nobody trades any more. */
        void back() { tray = new ArrayList<>(give(tray)); }
    }

    final Guy ann = new Guy("ann", 6), bob = new Guy("bob", 6);
    List<Entry<String>> file = List.of();
    int failWrites;
    boolean landsAnyway;
    Point dieAt;
    final List<String> alerts = new ArrayList<>();
    TradeBook<String> book = open();

    TradeBook<String> open() {
        return new TradeBook<>(file, l -> {
            boolean fail = failWrites > 0 && failWrites-- > 0;
            if (!fail || landsAnyway) file = List.copyOf(l);
            if (fail) throw new IOException("disk full");
        }, u -> {
            Guy g = u.equals(ann.id) ? ann : bob;
            if (g.unreadable) throw new IllegalStateException("unreadable");
            return g.fileSeq;
        }, alerts::add, p -> { if (p == dieAt) { dieAt = null; throw new Dead(); } });
    }

    void restart() {
        ann.crash();
        bob.crash();
        book = open();
    }

    void join(Guy g) {
        book.join(g);
        g.back();
    }

    Map<String, Integer> all() {
        Map<String, Integer> m = new TreeMap<>();
        for (Guy g : List.of(ann, bob)) for (List<String> l : List.of(g.inv, g.tray)) for (String s : l) m.merge(s, 1, Integer::sum);
        return m;
    }

    void start() {
        ann.inv.addAll(List.of("diamond", "pick", "dirt"));
        bob.inv.addAll(List.of("emerald", "gun"));
        ann.save();
        bob.save();
    }

    @Test void aTradeSwapsTheTrays() {
        start();
        ann.offer(2);
        bob.offer(1);
        assertEquals(Result.YES, book.trade(ann, bob));
        assertEquals(List.of("dirt", "emerald"), ann.inv);
        assertEquals(List.of("gun", "diamond", "pick"), bob.inv);
        assertTrue(ann.tray.isEmpty() && bob.tray.isEmpty() && file.isEmpty() && book.open().isEmpty());
        assertEquals(ann.inv, ann.fileInv);
        assertEquals(Result.NO, book.trade(ann, ann));
    }

    @Test void killedAtEveryStep() {
        for (Point p : Point.values()) for (boolean bobFirst : new boolean[] {false, true}) {
            TradeBookTest t = new TradeBookTest();
            t.start();
            Map<String, Integer> before = t.all();
            t.ann.offer(2);
            t.bob.offer(1);
            t.dieAt = p;
            assertThrows(Dead.class, () -> t.book.trade(t.ann, t.bob));
            t.restart();
            for (Guy g : bobFirst ? List.of(t.bob, t.ann) : List.of(t.ann, t.bob)) t.join(g);
            assertEquals(before, t.all(), p + "");
            boolean done = p != Point.SAVED_BEFORE;
            assertEquals(done, t.ann.inv.contains("emerald"), p + "");
            assertEquals(done, t.bob.inv.contains("diamond"), p + "");
            assertTrue(t.book.open().isEmpty() && t.file.isEmpty(), p + "");
        }
    }

    @Test void oneSideJoinsAndTheServerDiesAgain() {
        start();
        Map<String, Integer> before = all();
        ann.offer(1);
        bob.offer(1);
        dieAt = Point.NOTED;
        assertThrows(Dead.class, () -> book.trade(ann, bob));
        for (int i = 0; i < 3; i++) {
            restart();
            join(ann);
            assertTrue(ann.inv.contains("emerald"));
            assertEquals(1, book.open().size(), "bob hasn't been here yet");
            assertTrue(!book.busy(ann.id) && book.busy(bob.id), "ann is through and may trade with others (B29)");
        }
        join(bob);
        assertEquals(before, all());
        assertFalse(book.busy(ann.id));
    }

    @Test void whatDoesntFitWaitsInTheTray() {
        start();
        bob.inv.addAll(List.of("a", "b", "c", "d"));
        bob.save();
        Map<String, Integer> before = all();
        ann.offer(3);
        dieAt = Point.SAVED_ALL;
        assertThrows(Dead.class, () -> book.trade(ann, bob));
        restart();
        join(ann);
        join(bob);
        assertEquals(before, all());
        assertEquals(3, bob.tray.size());
    }

    @Test void aSaveThatDoesntLandCallsItOffOrIsMadeUpFor() {
        start();
        Map<String, Integer> before = all();
        ann.offer(1);
        bob.offer(1);
        bob.savesFail = true;
        assertEquals(Result.NO, book.trade(ann, bob));
        assertTrue(file.isEmpty());
        assertEquals(List.of("diamond"), ann.tray);
        bob.savesFail = false;
        bob.unreadable = true;
        assertEquals(Result.NO, book.trade(ann, bob));
        bob.unreadable = false;
        // the second save of bob fails: it counts, and is saved later
        TradeBook<String> b = new TradeBook<>(List.of(), l -> file = List.copyOf(l), u -> u.equals(ann.id) ? ann.fileSeq : bob.fileSeq, alerts::add, p -> { if (p == Point.NOTED) bob.savesFail = true; });
        assertEquals(Result.LATER, b.trade(ann, bob));
        assertTrue(b.unsaved(bob) && !b.unsaved(ann));
        assertEquals(Result.NO, b.trade(ann, bob));
        bob.savesFail = false;
        bob.save();
        b.close();
        assertTrue(b.open().isEmpty() && file.isEmpty() && !b.unsaved(bob));
        assertEquals(before, all());
    }

    @Test void aJournalThatCantBeWrittenCallsItOff() {
        for (boolean anyway : new boolean[] {false, true}) {
            TradeBookTest t = new TradeBookTest();
            t.start();
            Map<String, Integer> before = t.all();
            t.ann.offer(1);
            t.bob.offer(1);
            t.failWrites = 1;
            t.landsAnyway = anyway;
            assertEquals(Result.NO, t.book.trade(t.ann, t.bob));
            t.ann.back();
            t.bob.back();
            assertEquals(1, t.alerts.size());
            t.ann.save();
            t.bob.save();
            t.restart();
            t.join(t.ann);
            t.join(t.bob);
            assertEquals(before, t.all());
            assertFalse(t.ann.inv.contains("emerald"));
            assertTrue(t.file.isEmpty());
        }
    }

    @Test void aJournalThatCantBeClearedIsHarmless() {
        start();
        ann.offer(1);
        bob.offer(1);
        TradeBook<String> b = new TradeBook<>(List.of(), l -> { if (l.isEmpty()) throw new IOException("disk full"); file = List.copyOf(l); }, u -> u.equals(ann.id) ? ann.fileSeq : bob.fileSeq, alerts::add, p -> { });
        assertEquals(Result.LATER, b.trade(ann, bob));
        Map<String, Integer> after = all();
        restart();
        join(ann);
        join(bob);
        assertEquals(after, all());
        assertTrue(file.isEmpty());
    }

    @Test void aFileFromAnOldBackupGetsNothing() {
        start();
        ann.offer(1);
        bob.offer(1);
        dieAt = Point.SAVED_ONE;
        assertThrows(Dead.class, () -> book.trade(ann, bob));
        bob.fileSeq = 0;
        restart();
        join(bob);
        join(bob);
        assertFalse(bob.inv.contains("diamond"));
        assertEquals(1, alerts.size());
        assertTrue(book.open().isEmpty() && !book.busy(bob.id), "nobody is locked out for good (B29)");
        restart();
        join(bob);
        assertFalse(bob.inv.contains("diamond"));
    }

    /** Ann is through, bob never came back: ann trades on, with the old entry still there. */
    @Test void whoIsThroughTradesOnWhileTheOtherIsMissing() {
        start();
        Guy eve = new Guy("eve", 6);
        eve.inv.add("map");
        eve.save();
        ann.offer(1);
        bob.offer(1);
        dieAt = Point.NOTED;
        assertThrows(Dead.class, () -> book.trade(ann, bob));
        restart();
        join(ann);
        List<Guy> all = List.of(ann, bob, eve);
        for (Point p : Point.values()) {
            TradeBook<String> b = new TradeBook<>(file, l -> file = List.copyOf(l), u -> all.stream().filter(g -> g.id.equals(u)).findFirst().orElseThrow().fileSeq,
                    alerts::add, q -> { if (q == p) throw new Dead(); });
            ann.offer(1);
            eve.offer(1);
            assertThrows(Dead.class, () -> b.trade(ann, eve));
            ann.crash();
            eve.crash();
            for (Guy g : List.of(eve, ann)) { bookOf(all).join(g); g.back(); }
            List<String> things = new ArrayList<>(ann.inv);
            things.addAll(eve.inv);
            things.sort(null);
            assertEquals(List.of("dirt", "emerald", "map", "pick"), things, p + "");
        }
        bob.crash();
        bookOf(all).join(bob);
        bob.back();
        assertEquals(List.of("diamond", "gun"), bob.inv.stream().sorted().toList());
        assertTrue(file.isEmpty());
    }

    private TradeBook<String> bookOf(List<Guy> all) {
        return new TradeBook<>(file, l -> file = List.copyOf(l), u -> all.stream().filter(g -> g.id.equals(u)).findFirst().orElseThrow().fileSeq, alerts::add, q -> { });
    }

    @Test void anyFailureOfTheJournalCallsItOff() {
        start();
        Map<String, Integer> before = all();
        ann.offer(1);
        bob.offer(1);
        TradeBook<String> b = new TradeBook<>(List.of(), l -> { throw new IllegalStateException("an item that can't be written"); }, u -> u.equals(ann.id) ? ann.fileSeq : bob.fileSeq, alerts::add, p -> { });
        assertEquals(Result.NO, b.trade(ann, bob));
        assertTrue(b.open().isEmpty());
        assertEquals(before, all());
    }

    /** The timer asks every 5 s: a full disk is reported once, not every time (B32). */
    @Test void aFullDiskIsReportedOnce() {
        start();
        ann.offer(1);
        bob.offer(1);
        boolean[] full = {true};
        TradeBook<String> b = new TradeBook<>(List.of(), l -> { if (l.isEmpty() && full[0]) throw new IOException("disk full"); file = List.copyOf(l); }, u -> u.equals(ann.id) ? ann.fileSeq : bob.fileSeq, alerts::add, p -> { });
        assertEquals(Result.LATER, b.trade(ann, bob));
        for (int i = 0; i < 10; i++) b.close();
        assertEquals(1, alerts.size());
        full[0] = false;
        b.close();
        assertTrue(b.open().isEmpty() && file.isEmpty());
        ann.offer(1);
        full[0] = true;
        assertEquals(Result.LATER, b.trade(ann, bob));
        for (int i = 0; i < 10; i++) b.close();
        assertEquals(2, alerts.size(), "a new time is told again");
    }

    /** Bob never comes back: nobody reads his file, or ann's, every 5 s for the rest of the season (B32). */
    @Test void aMissingPlayersFileIsntReadAgainAndAgain() {
        start();
        ann.offer(1);
        bob.offer(1);
        dieAt = Point.NOTED;
        assertThrows(Dead.class, () -> book.trade(ann, bob));
        ann.crash();
        bob.crash();
        int[] reads = {0};
        TradeBook<String> b = new TradeBook<>(file, l -> file = List.copyOf(l), u -> { reads[0]++; return u.equals(ann.id) ? ann.fileSeq : bob.fileSeq; }, alerts::add, p -> { });
        b.join(ann);
        for (int i = 0; i < 100; i++) b.close();
        assertTrue(reads[0] <= 4, reads[0] + " reads");
        assertEquals(1, b.open().size());
        b.join(bob);
        assertTrue(b.open().isEmpty() && file.isEmpty());
    }

    /** Bob's second save fails, then an autosave works before the timer looks: that closes the trade too. */
    @Test void aSaveBySomebodyElseIsNoticed() {
        start();
        ann.offer(1);
        bob.offer(1);
        TradeBook<String> b = new TradeBook<>(List.of(), l -> file = List.copyOf(l), u -> u.equals(ann.id) ? ann.fileSeq : bob.fileSeq, alerts::add, p -> { if (p == Point.NOTED) bob.savesFail = true; });
        assertEquals(Result.LATER, b.trade(ann, bob));
        bob.savesFail = false;
        bob.save();
        assertFalse(b.unsaved(bob));
        b.close();
        assertTrue(b.open().isEmpty() && file.isEmpty());
    }

    /** Offers, calling off, autosaves, trades and crashes in any order: nothing is ever there twice or missing. */
    @Test void anythingInAnyOrder() {
        int crashes = 0, trades = 0;
        for (int run = 0; run < 400; run++) {
            Random r = new Random(run);
            TradeBookTest t = new TradeBookTest();
            t.start();
            Map<String, Integer> before = t.all();
            boolean[] in = {true, true};
            for (int step = 0; step < 60; step++) {
                Guy g = r.nextBoolean() ? t.ann : t.bob;
                boolean both = in[0] && in[1], here = in[g == t.ann ? 0 : 1];
                if (here) switch (r.nextInt(5)) {
                    case 0 -> g.offer(1 + r.nextInt(3));
                    case 1 -> g.back();
                    case 2 -> g.save();
                    default -> {
                        if (!both) break;
                        t.dieAt = r.nextInt(3) == 0 ? null : Point.values()[r.nextInt(Point.values().length)];
                        try {
                            if (t.book.trade(t.ann, t.bob) == Result.YES) trades++;
                        } catch (Dead d) {
                            crashes++;
                            t.restart();
                            in = new boolean[2];
                        }
                        t.dieAt = null;
                    }
                }
                if (!here) { t.join(g); in[g == t.ann ? 0 : 1] = true; }
                if (in[0] && in[1]) assertEquals(before, t.all(), "run " + run + " step " + step);
            }
        }
        System.out.println(trades + " trades, " + crashes + " crashes");
        assertTrue(crashes > 1000 && trades > 1000, trades + " " + crashes);
    }
}
