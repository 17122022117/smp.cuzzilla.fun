package fun.cuzzilla.smp.polish.core;

import fun.cuzzilla.smp.polish.core.BaseBook.Base;
import fun.cuzzilla.smp.polish.core.BaseBook.Kind;
import fun.cuzzilla.smp.polish.core.BaseBook.Owed;
import fun.cuzzilla.smp.polish.core.BaseBook.Point;
import fun.cuzzilla.smp.polish.core.BaseBook.Rec;
import fun.cuzzilla.smp.polish.core.BaseBook.Result;
import fun.cuzzilla.smp.polish.core.ShopItems.Stack;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** The base records: every change with items lands exactly once, wherever the server dies or a file fails. */
class BaseBookTest {
    static final Stack BLOCK = ShopFakes.st("base", 1);
    static final Base HERE = new Base("world", 1000, 64, 1000, 0, 5);

    static final class Disk implements BaseBook.Disk {
        Map<UUID, Rec> file = new LinkedHashMap<>();
        boolean fail;
        @Override public void write(Map<UUID, Rec> all) throws IOException {
            if (fail) throw new IOException("disk full");
            file = new LinkedHashMap<>(all);
        }
    }

    final Disk disk = new Disk();
    final List<String> alerts = new ArrayList<>();
    BaseBook book = new BaseBook(disk, alerts::add);
    final ShopFakes.Player p = new ShopFakes.Player("ann");

    { p.give(BLOCK, 1).give(ShopFakes.DIAMOND, 20); p.save(); }

    long blocks() { return ShopItems.count(p.inv, "base"); }
    long diamonds() { return ShopItems.count(p.inv, "diamond"); }
    /** One base block exists: in the inventory, standing, or owed. */
    void oneBlock() {
        Rec r = book.get(p.id);
        assertEquals(1, blocks() + (r.base() == null ? 0 : 1) + r.owed().stream().filter(o -> o.kind() == Kind.BASE).count(), r + " " + blocks());
    }

    Result place() {
        return book.commit(p, BaseBook.without(p.storage(), BLOCK, 1, 0), r -> r.withBase(HERE), "place");
    }

    Result upgrade() {
        return book.commit(p, BaseBook.without(p.storage(), ShopFakes.DIAMOND, 16, 0), r -> r.withBase(r.base().withLevel(1)), "upgrade");
    }

    /** kill -9: only the two files are left. */
    void restart() {
        p.reload();
        book = new BaseBook(disk, alerts::add);
        book.load(disk.file, u -> p.savedPseq());
    }

    @Test void placeTakesTheBlockAndUpgradeTakesThePriceOnce() {
        assertEquals(Result.OK, place());
        assertEquals(0, blocks());
        assertEquals(HERE, book.get(p.id).base());
        assertEquals(Result.OK, upgrade());
        assertEquals(4, diamonds());
        restart();
        assertEquals(1, book.get(p.id).base().level());
        assertEquals(4, diamonds());
        assertNull(disk.file.get(p.id).journal(), "a settled change leaves no journal after the start");
    }

    @Test void aCrashAtEveryPointKeepsOneBlockAndOnePrice() {
        for (Point at : Point.values()) {
            setUpAgain();
            book.crashAt(at, () -> { throw new ShopTxn.Crash(at.name()); });
            assertThrows(ShopTxn.Crash.class, this::place, at.name());
            restart();
            oneBlock();
            assertEquals(at == Point.APPLIED || at == Point.WRITTEN ? 1 : 0, blocks(), at.name());
            if (book.get(p.id).base() == null) assertEquals(Result.OK, place());
            book.crashAt(at, () -> { throw new ShopTxn.Crash(at.name()); });
            assertThrows(ShopTxn.Crash.class, this::upgrade, at.name());
            restart();
            oneBlock();
            assertEquals(20, diamonds() + 16 * book.get(p.id).base().level(), at.name() + ": paid and bigger, or neither");
        }
    }

    static final Stack BELL = ShopFakes.st("alarm", 1);

    /** One alarm exists: in the inventory, standing, or owed. */
    void oneAlarm(String at) {
        Rec r = book.get(p.id);
        assertEquals(1, ShopItems.count(p.inv, "alarm") + (r.alarm().up() ? 1 : 0) + r.owed().stream().filter(o -> o.kind() == Kind.ALARM).count(), at + " " + r);
    }

    /** The base block and its alarm come down in one step: both in the inventory or both standing. */
    @Test void theAlarmGoesUpAndComesDownWithTheBaseOnceWhereverTheServerDies() {
        for (Point at : Point.values()) for (int step = 0; step < 2; step++) {
            setUpAgain();
            p.give(BELL, 1);
            p.save();
            assertEquals(Result.OK, place());
            java.util.function.Supplier<Result> up = () -> book.commit(p, BaseBook.without(p.storage(), BELL, 1, 0), r -> r.withAlarm(r.alarm().at("world", 1010, 64, 1000)), "alarm-place");
            java.util.function.Supplier<Result> down = () -> book.commit(p, BaseBook.with(BaseBook.with(p.storage(), BLOCK), BELL),
                    r -> r.withBase(null).withAlarm(r.alarm().down()), "down");
            if (step == 1) assertEquals(Result.OK, up.get());
            book.crashAt(at, () -> { throw new ShopTxn.Crash(at.name()); });
            assertThrows(ShopTxn.Crash.class, step == 0 ? up::get : down::get);
            restart();
            oneAlarm(at + " " + step);
            oneBlock();
            Rec r = book.get(p.id);
            boolean done = at == Point.SAVED || at == Point.DONE;
            assertEquals(step == 0 ? done : !done, r.alarm().up(), at + " " + step);
            if (step == 1) assertEquals(r.base() != null, r.alarm().up(), "never one without the other");
        }
    }

    private void setUpAgain() {
        java.util.Arrays.fill(p.inv, null);
        p.pseq = 0;
        p.give(BLOCK, 1).give(ShopFakes.DIAMOND, 20);
        p.save();
        disk.file = new LinkedHashMap<>();
        restart();
    }

    @Test void aFullDiskChangesNothing() {
        disk.fail = true;
        assertEquals(Result.FAILED, place());
        assertEquals(1, blocks());
        assertEquals(Rec.NONE, book.get(p.id));
        assertFalse(book.change(p.id, r -> r.withNoBaseUntil(9)));
        assertEquals(0, book.get(p.id).noBaseUntil());
        disk.fail = false;
        assertEquals(Result.OK, place());
        oneBlock();
    }

    @Test void aPlayerSaveThatDoesNotLandHoldsTheRecordUntilOneDoes() {
        p.saveSilentlyFails = true;
        assertEquals(Result.FAILED, place(), "the file still has the old counter, so it is settled at once: undone");
        oneBlock();
        assertEquals(1, blocks());
        p.saveSilentlyFails = false;
        p.readBackThrows = true;
        assertEquals(Result.HELD, place());
        assertEquals(1, blocks());
        assertTrue(book.held(p.id));
        assertEquals(Result.HELD, place(), "nothing moves on a held record");
        assertFalse(book.change(p.id, r -> r.withNoBaseUntil(9)));
        assertTrue(book.change(UUID.randomUUID(), r -> r.withNoBaseUntil(9)), "everyone else goes on");
        assertNotNull(disk.file.get(p.id).journal(), "and their writes keep its journal");
        p.readBackThrows = false;
        restart();                                            // whatever the file has now, one block exists
        oneBlock();
    }

    @Test void aHeldRecordSettlesWithTheNextGoodSave() {
        p.readBackThrows = true;
        assertEquals(Result.HELD, place());
        assertFalse(book.settle(p));
        p.readBackThrows = false;
        assertTrue(book.settle(p));
        assertFalse(book.held(p.id));
        assertEquals(1, blocks());
        assertNull(book.get(p.id).base());
        assertEquals(Result.OK, place());
        restart();
        oneBlock();
    }

    @Test void anUnreadableFileAtTheStartWaitsForThePlayer() {
        book.crashAt(Point.SAVED, () -> { throw new ShopTxn.Crash("x"); });
        assertThrows(ShopTxn.Crash.class, this::place);
        p.readBackThrows = true;
        restart();
        assertTrue(book.held(p.id));
        p.readBackThrows = false;
        assertTrue(book.settle(p));
        assertEquals(HERE, book.get(p.id).base());
        oneBlock();
    }

    @Test void owedThingsAreHandedOverOnce() {
        place();
        assertTrue(book.change(p.id, r -> r.withBase(null).plus(new Owed("a", Kind.BASE, 0, null, true)).withNoBaseUntil(99).tell("fell")));
        oneBlock();
        book.crashAt(Point.WRITTEN, () -> { throw new ShopTxn.Crash("x"); });
        assertThrows(ShopTxn.Crash.class, this::take);
        restart();
        oneBlock();
        assertEquals(1, book.get(p.id).owed().size());
        assertEquals(Result.OK, take());
        restart();
        oneBlock();
        assertEquals(1, blocks());
        assertEquals(99, book.get(p.id).noBaseUntil());
        assertEquals(List.of("fell"), book.get(p.id).news());
    }

    private Result take() {
        return book.commit(p, BaseBook.with(p.storage(), BLOCK), r -> r.minus("a"), "hand-over");
    }

    @Test void slotsNeedTheWholePriceAndRoomForAll() {
        assertNull(BaseBook.without(p.storage(), ShopFakes.DIAMOND, 21, 0));
        Stack[] held = new Stack[36];
        held[3] = ShopFakes.DIAMOND.withCount(5);
        held[7] = ShopFakes.DIAMOND.withCount(10);
        Stack[] left = BaseBook.without(held, ShopFakes.DIAMOND, 11, 7);
        assertNull(left[7]);
        assertEquals(4, left[3].count());
        Stack[] full = new Stack[36];
        java.util.Arrays.fill(full, BLOCK);
        assertNull(BaseBook.with(full, BLOCK));
    }
}
