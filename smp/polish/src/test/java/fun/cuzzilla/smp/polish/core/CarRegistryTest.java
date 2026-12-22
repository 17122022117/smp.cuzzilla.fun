package fun.cuzzilla.smp.polish.core;

import static fun.cuzzilla.smp.polish.core.CarRegistry.State.*;
import static fun.cuzzilla.smp.polish.core.CarRegistry.Verdict.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** § No dupes: of all the copies of a car that can exist, exactly one is the car. */
class CarRegistryTest {
    private final CarRegistry reg = new CarRegistry();
    private final UUID a = new UUID(0, 1), b = new UUID(0, 2);

    private CarRegistry.Entry car(UUID who) {
        return reg.create(who, "x", "cagouille", 4, 9, 40, 0);
    }

    @Test
    void placingAndPickingUpMovesTheGeneration() {
        var e = car(a);
        assertEquals(1, e.gen);
        assertEquals(OK, reg.place(e.id, 1, 3, w -> true));
        assertEquals(PLACED, e.state);
        assertEquals(2, e.gen);
        assertEquals(STALE, reg.place(e.id, 1, 3, w -> true), "a clone of the item");
        assertEquals(STALE, reg.place(e.id, 2, 3, w -> true), "it already stands somewhere");
        assertEquals(STALE, reg.pickup(e.id, 1));
        assertEquals(OK, reg.pickup(e.id, 2));
        assertEquals(ITEM, e.state);
        assertEquals(3, e.gen);
        assertEquals(STALE, reg.pickup(e.id, 2), "an entity from a backup");
        assertEquals(OK, reg.check(e.id, 3, ITEM));
        assertEquals(STALE, reg.check(e.id, 3, PLACED));
        assertEquals(UNKNOWN, reg.place(99, 1, 3, w -> true));
    }

    @Test
    void threePlacedCarsPerOwner() {
        int[] ids = new int[4];
        for (int i = 0; i < 4; i++) ids[i] = car(a).id;
        for (int i = 0; i < 3; i++) assertEquals(OK, reg.place(ids[i], 1, 3, w -> true));
        assertEquals(LIMIT, reg.place(ids[3], 1, 3, w -> true));
        assertEquals(1, reg.get(ids[3]).gen, "refused: nothing changed");
        assertEquals(OK, reg.place(car(b).id, 1, 3, w -> true), "someone else's count is their own");
        reg.pickup(ids[0], 2);
        assertEquals(OK, reg.place(ids[3], 1, 3, w -> true));
        assertEquals(3, reg.placedBy(a, w -> true));
    }

    @Test
    void whoeverPlacesTheItemOwnsTheCarAndItCountsForThem() {
        var e = car(a);                                         // built by a, the item handed to b
        for (int i = 0; i < 3; i++) reg.place(car(b).id, 1, 3, w -> true);
        assertEquals(LIMIT, reg.place(e.id, 1, b, "bee", 3, w -> true), "b's limit, not a's");
        assertEquals(a, e.owner, "refused: nothing changed");
        assertEquals(1, e.gen);
        var f = car(a);
        assertEquals(OK, reg.place(f.id, 1, new UUID(0, 3), "cee", 3, w -> true));
        assertEquals(new UUID(0, 3), f.owner);
        assertEquals("cee", f.ownerName);
        assertEquals(1, reg.placedBy(new UUID(0, 3), w -> true));
        assertEquals(0, reg.placedBy(a, w -> true), "the builder's count is untouched");
        reg.pickup(f.id, 2);
        assertEquals(new UUID(0, 3), f.owner, "picked up: still theirs, as an item (owed items and mail go to them)");
    }

    @Test
    void restoreMakesEveryOtherCopyStale() {
        var e = car(a);
        reg.place(e.id, 1, 3, w -> true);
        reg.restore(e.id);
        assertEquals(3, e.gen);
        assertEquals(ITEM, e.state);
        assertEquals(STALE, reg.check(e.id, 2, PLACED));
        reg.restore(e.id);
        assertEquals(STALE, reg.check(e.id, 3, ITEM), "restoring twice leaves one item");
        assertNull(reg.restore(99));
    }

    @Test
    void owedCarsAreTheOwnersItemsStillToHand() {
        var e = car(a);
        var other = car(b);
        e.owed = true;
        other.owed = true;
        assertEquals(java.util.List.of(e), reg.owed(a));
        reg.place(e.id, 1, 3, w -> true);
        assertTrue(reg.owed(a).isEmpty(), "a placed car is owed to nobody");
    }

    @Test
    void theLimitCountsOnlyWorldsThatAreThere() {
        for (int i = 0; i < 3; i++) {
            var e = car(a);
            reg.place(e.id, 1, 3, w -> true);
            e.world = i == 0 ? "testworld" : "world";
        }
        assertEquals(2, reg.placedBy(a, "world"::equals));
        assertEquals(OK, reg.place(car(a).id, 1, 3, "world"::equals), "the test world's car doesn't use up a slot");
    }

    @Test
    void idsAreNeverReused() {
        var e = car(a);
        reg.next(40);
        reg.remove(e.id);
        assertEquals(40, car(a).id);
        assertEquals(41, reg.next());
        CarRegistry.Entry old = new CarRegistry.Entry(77, a, "x", "quad", 4, 9);
        reg.put(old);
        assertEquals(78, car(a).id);
        assertEquals(3, reg.all().size());
    }

    /** Any sequence of the three operations with any copies ever made: at most one of them is the car. */
    @Test
    void atMostOneCopyIsValidWhateverHappens() {
        Random r = new Random(5);
        for (int run = 0; run < 200; run++) {
            var e = car(a);
            for (int k = 0; k < 40; k++) {
                int gen = 1 + r.nextInt(e.gen);
                switch (r.nextInt(3)) {
                    case 0 -> reg.place(e.id, gen, 1000, w -> true);
                    case 1 -> reg.pickup(e.id, gen);
                    default -> reg.restore(e.id);
                }
                int valid = 0;
                for (int g = 0; g <= e.gen + 1; g++)
                    for (var s : CarRegistry.State.values()) if (reg.check(e.id, g, s) == OK) valid++;
                assertEquals(1, valid);
            }
        }
    }
}
