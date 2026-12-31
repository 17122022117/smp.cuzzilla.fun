package fun.cuzzilla.smp.polish.core;

import fun.cuzzilla.smp.polish.core.ShopItems.Stack;
import fun.cuzzilla.smp.polish.core.TvBook.Point;
import fun.cuzzilla.smp.polish.core.TvBook.Rec;
import fun.cuzzilla.smp.polish.core.TvBook.Result;
import fun.cuzzilla.smp.polish.core.TvBook.Tv;
import fun.cuzzilla.smp.polish.core.TvBook.Who;
import fun.cuzzilla.smp.polish.core.TvSpot.Face;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** TVs and the items they're made of: every change lands exactly once, wherever the server dies or a file fails. */
class TvBookTest {
    static final Stack ITEM = ShopFakes.st("tv", 1);
    static final Tv ONE = new Tv("a", TvSpot.at("world", 10, 64, 10, Face.NORTH, 3, 2), 0, Who.FRIENDS);

    static final class Disk implements TvBook.Disk {
        Map<UUID, Rec> file = new LinkedHashMap<>();
        boolean fail;
        @Override public void write(Map<UUID, Rec> all) throws IOException {
            if (fail) throw new IOException("disk full");
            file = new LinkedHashMap<>(all);
        }
    }

    final Disk disk = new Disk();
    final List<String> alerts = new ArrayList<>();
    TvBook book = new TvBook(disk, alerts::add);
    ShopFakes.Player p = fresh();

    static ShopFakes.Player fresh() {
        ShopFakes.Player p = new ShopFakes.Player("ann");
        p.give(ITEM, 1).give(ShopFakes.DIAMOND, 20);
        p.save();
        return p;
    }

    long items() { return ShopItems.count(p.inv, "tv"); }
    long diamonds() { return ShopItems.count(p.inv, "diamond"); }
    void oneTv() { assertEquals(1, items() + book.get(p.id).tvs().size()); }

    Result place() { return book.commit(p, TvBook.pay(p.storage(), List.of(ITEM), 0), r -> r.withName("ann").plus(ONE), "place"); }
    Result bigger() {
        return book.commit(p, TvBook.pay(p.storage(), List.of(ShopFakes.DIAMOND.withCount(8)), 0),
                r -> r.change("a", t -> t.with(t.spot().resized(5, 3), t.tier() + 1)), "bigger");
    }
    Result down() { return book.commit(p, BaseBook.with(p.storage(), ITEM), r -> r.minus("a"), "down"); }

    void restart() {
        p.reload();
        book = new TvBook(disk, alerts::add);
        book.load(disk.file, u -> p.savedPseq());
    }

    @Test void upBiggerAndDownAgainKeepsOneTv() {
        assertEquals(Result.OK, place());
        assertEquals(Result.OK, bigger());
        assertEquals(12, diamonds());
        restart();
        assertEquals(5, book.get(p.id).tv("a").spot().w());
        oneTv();
        assertEquals(Result.OK, down());
        restart();
        oneTv();
        assertEquals(1, items());
        assertTrue(disk.file.isEmpty());
    }

    @Test void aCrashAtEveryPointOfEveryChange() {
        for (Point at : Point.values()) {
            p = fresh();
            disk.file = new LinkedHashMap<>();
            restart();
            for (String op : List.of("place", "bigger", "down")) {
                java.util.function.Supplier<Result> go = op.equals("place") ? this::place : op.equals("bigger") ? this::bigger : this::down;
                book.crashAt(at, () -> { throw new ShopTxn.Crash(at.name()); });
                assertThrows(ShopTxn.Crash.class, go::get, at + " " + op);
                restart();
                oneTv();
                int tier = book.get(p.id).tvs().isEmpty() ? -1 : book.get(p.id).tv("a").tier();
                boolean done = switch (op) { case "place" -> tier == 0; case "bigger" -> tier == 1; default -> tier == -1; };
                assertEquals(at == Point.SAVED || at == Point.DONE, done, at + " " + op);
                if (!done) assertEquals(Result.OK, go.get());
                assertEquals(op.equals("place") ? 20 : 12, diamonds(), at + " " + op);
            }
        }
    }

    @Test void aBrokenOneIsOwedAndHandedOverOnce() {
        place();
        assertTrue(book.change(p.id, r -> r.change("a", t -> t.with(null, t.tier()))));
        oneTv();
        assertTrue(book.get(p.id).standing().isEmpty());
        for (Point at : Point.values()) {
            book.crashAt(at, () -> { throw new ShopTxn.Crash(at.name()); });
            if (book.get(p.id).tvs().isEmpty()) break;
            assertThrows(ShopTxn.Crash.class, this::down);
            restart();
            oneTv();
        }
        assertEquals(1, items());
    }

    @Test void aFullDiskOrALostSaveMovesNothing() {
        disk.fail = true;
        assertEquals(Result.FAILED, place());
        assertEquals(1, items());
        disk.fail = false;
        p.readBackThrows = true;
        assertEquals(Result.HELD, place());
        assertEquals(1, items());
        assertEquals(Result.HELD, place());
        assertFalse(book.change(p.id, r -> r.plus(ONE)));
        p.readBackThrows = false;
        assertTrue(book.settle(p));
        oneTv();
        assertEquals(Result.OK, place());
        oneTv();
    }

    @Test void aPriceIsPaidWholeOrNotAtAll() {
        assertNull(TvBook.pay(p.storage(), List.of(ShopFakes.DIAMOND.withCount(8), ShopFakes.st("gold", 1)), 0));
        assertNull(TvBook.pay(p.storage(), List.of(ShopFakes.DIAMOND.withCount(12), ShopFakes.DIAMOND.withCount(12)), 0));
        assertEquals(20, diamonds());
    }

    @Test void whereATvStands() {
        for (Face f : Face.values()) for (int[] s : new int[][] {{3, 2}, {5, 3}, {7, 4}, {9, 5}, {16, 9}}) {
            TvSpot t = TvSpot.at("world", -7, 64, 1000, f, s[0], s[1]);
            assertEquals(new TvSpot.Cell(-7, 64, 1000), t.foot());
            assertEquals(s[0] * s[1], new HashSet<>(t.cells()).size());
            assertTrue(t.cells().contains(t.foot()));
            for (TvSpot.Cell c : t.cells()) assertTrue(t.has(c.x(), c.y(), c.z()));
            assertFalse(t.has(-7 + f.nx, 64, 1000 + f.nz));
            assertFalse(t.has(-7, 64 + s[1], 1000));
            assertEquals(t.foot(), t.resized(9, 5).foot());
            assertTrue(t.inFront(-6.5 + 3 * f.nx, 1000.5 + 3 * f.nz));
            assertFalse(t.inFront(-6.5 - 3 * f.nx, 1000.5 - 3 * f.nz));
        }
        TvSpot a = TvSpot.at("world", 0, 64, 0, Face.NORTH, 3, 2);
        assertTrue(a.overlaps(TvSpot.at("world", 1, 65, 0, Face.SOUTH, 3, 2)));
        assertFalse(a.overlaps(TvSpot.at("world", 3, 64, 0, Face.NORTH, 3, 2)));
        assertFalse(a.overlaps(TvSpot.at("nether", 0, 64, 0, Face.NORTH, 3, 2)));
    }
}
