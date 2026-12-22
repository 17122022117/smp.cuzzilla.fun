package fun.cuzzilla.smp.polish.core;

import static org.junit.jupiter.api.Assertions.*;

import fun.cuzzilla.smp.polish.core.CarRegistry.Entry;
import fun.cuzzilla.smp.polish.core.CarRegistry.State;
import fun.cuzzilla.smp.polish.core.CarRegistry.Verdict;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Anti-dupe audit of the car registry (docs/CARS-PLAN.md § No dupes): of everything that ever named a car (an item, a
 * standing entity), exactly one is the car at any moment, whatever the order of place, pickup and restore.
 */
class CarAuditRegistryTest {
    private static final UUID A = UUID.randomUUID(), B = UUID.randomUUID();

    /** Something in the world that names a car: an item (State.ITEM) or a standing entity (State.PLACED). */
    private record Copy(int id, int gen, State as) {
    }

    private static int valid(CarRegistry r, List<Copy> copies) {
        int n = 0;
        for (Copy c : copies) if (r.check(c.id, c.gen, c.as) == Verdict.OK) n++;
        return n;
    }

    @Test
    void twoCopiesOfOneItemParkOneCar() {                        // a creative clone, or two right-clicks in one tick
        CarRegistry r = new CarRegistry();
        Entry e = r.create(A, "a", "quad", 4, 9, 30, 2);
        int gen = e.gen;
        assertEquals(Verdict.OK, r.place(e.id, gen, A, "a", 3, w -> true));
        assertEquals(Verdict.STALE, r.place(e.id, gen, A, "a", 3, w -> true), "the second click with the same item");
        assertEquals(Verdict.STALE, r.place(e.id, gen, B, "b", 3, w -> true), "the clone in someone else's hand");
        assertEquals(1, r.placedBy(A, w -> true));
        assertEquals(0, r.placedBy(B, w -> true));
        assertEquals(gen + 1, e.gen, "one place, one generation");
    }

    @Test
    void aRefusedPlacementLeavesTheItemACar() {                  // at the limit: nothing changes, the item is still good
        CarRegistry r = new CarRegistry();
        for (int i = 0; i < 3; i++) {
            Entry p = r.create(A, "a", "quad", 4, 9, 30, 2);
            assertEquals(Verdict.OK, r.place(p.id, p.gen, A, "a", 3, w -> true));
        }
        Entry e = r.create(A, "a", "quad", 4, 9, 30, 2);
        int gen = e.gen;
        assertEquals(Verdict.LIMIT, r.place(e.id, gen, A, "a", 3, w -> true));
        assertEquals(State.ITEM, e.state);
        assertEquals(gen, e.gen);
        assertEquals(A, e.owner);
        assertEquals(Verdict.OK, r.check(e.id, gen, State.ITEM));
        assertEquals(Verdict.OK, r.place(e.id, gen, B, "b", 3, w -> true), "someone under their limit can park it");
        assertEquals(B, e.owner, "and then it is theirs");
        assertEquals(3, r.placedBy(A, w -> true), "the limit is counted per who parked, from the registry");
    }

    @Test
    void theLimitCountsCarsThatAreNotLoadedButNotOtherWorldsOrPeople() {
        CarRegistry r = new CarRegistry();
        String[] worlds = {"season", "season", "testworld"};
        for (String w : worlds) {
            Entry p = r.create(A, "a", "quad", 4, 9, 30, 2);
            assertEquals(Verdict.OK, r.place(p.id, p.gen, A, "a", 99, x -> true));
            p.world = w;                                         // (nothing here knows or asks whether its chunk is loaded)
        }
        Entry other = r.create(B, "b", "quad", 4, 9, 30, 2);
        r.place(other.id, other.gen, B, "b", 99, x -> true);
        other.world = "season";
        assertEquals(2, r.placedBy(A, "season"::equals));
        Entry e = r.create(A, "a", "quad", 4, 9, 30, 2);
        assertEquals(Verdict.LIMIT, r.place(e.id, e.gen, A, "a", 2, "season"::equals));
        assertEquals(Verdict.OK, r.place(e.id, e.gen, A, "a", 3, "season"::equals));
    }

    @Test
    void pickedUpTwiceInOneTickGivesOneItem() {
        CarRegistry r = new CarRegistry();
        Entry e = r.create(A, "a", "quad", 4, 9, 30, 2);
        r.place(e.id, e.gen, A, "a", 3, w -> true);
        int standing = e.gen;
        assertEquals(Verdict.OK, r.pickup(e.id, standing));
        assertEquals(Verdict.STALE, r.pickup(e.id, standing), "the second click on the same standing car");
        assertEquals(standing + 1, e.gen);
        assertEquals(Verdict.OK, r.check(e.id, e.gen, State.ITEM));
        assertEquals(Verdict.STALE, r.check(e.id, standing, State.PLACED), "an entity of the old generation is no car");
        assertEquals(Verdict.STALE, r.check(e.id, e.gen, State.PLACED), "nor is anything standing while the car is an item");
    }

    @Test
    void whatACarIsWorthStaysInTheEntryThroughEveryChange() {    // the trunk is never in the item
        CarRegistry r = new CarRegistry();
        Entry e = r.create(A, "a", "quad", 4, 9, 30, 2);
        e.trunk[0] = new byte[] {1, 2, 3};
        e.trunk[8] = new byte[] {9};
        e.wear[1] = 0.5;
        e.paint = 4;
        e.health = 17;
        e.fuel = 1.5;
        e.odometer = 12;
        Runnable same = () -> {
            assertArrayEquals(new byte[] {1, 2, 3}, e.trunk[0]);
            assertArrayEquals(new byte[] {9}, e.trunk[8]);
            assertEquals(0.5, e.wear[1]);
            assertEquals(4, e.paint);
            assertEquals(17, e.health);
            assertEquals(1.5, e.fuel);
            assertEquals(12, e.odometer);
        };
        r.place(e.id, e.gen, B, "b", 3, w -> true);
        same.run();
        r.pickup(e.id, e.gen);
        same.run();
        r.restore(e.id);
        same.run();
        r.place(e.id, e.gen, A, "a", 3, w -> true);
        r.restore(e.id);                                          // (taken out of the world by us: the void, walled in, an op)
        same.run();
        assertEquals(State.ITEM, e.state);
        assertNull(e.exact);
        assertEquals("", e.world);
    }

    @Test
    void anOwedCarGivenAgainMakesTheEarlierItemWorthless() {     // a crash after the item was saved, before "not owed" was
        CarRegistry r = new CarRegistry();
        Entry e = r.create(A, "a", "quad", 4, 9, 30, 2);
        e.owed = true;
        int handed = e.gen;                                       // this item did reach the inventory
        assertEquals(List.of(e), r.owed(A));
        assertTrue(r.owed(B).isEmpty(), "owed to its owner only");
        r.restore(e.id);                                          // the login after the crash (SurvivalCars.giveOwed)
        assertEquals(Verdict.STALE, r.check(e.id, handed, State.ITEM));
        assertEquals(Verdict.OK, r.check(e.id, e.gen, State.ITEM));
        e.owed = false;
        assertTrue(r.owed(A).isEmpty());
        // a placed car is never "owed" however the flag stands (place clears it; a hand-edited file can't re-give it)
        r.place(e.id, e.gen, A, "a", 3, w -> true);
        e.owed = true;
        assertTrue(r.owed(A).isEmpty());
    }

    @Test
    void idsAreNeverGivenOutTwice() {                            // an old item must never name a newer car
        CarRegistry r = new CarRegistry();
        Entry one = r.create(A, "a", "quad", 4, 9, 30, 2), two = r.create(A, "a", "quad", 4, 9, 30, 2);
        r.remove(two.id);
        r.remove(one.id);
        Entry three = r.create(A, "a", "quad", 4, 9, 30, 2);
        assertEquals(3, three.id);
        assertEquals(Verdict.UNKNOWN, r.check(one.id, 1, State.ITEM));
        assertEquals(Verdict.UNKNOWN, r.place(two.id, 1, A, "a", 3, w -> true));
    }

    /**
     * Any order of place, refused place, pickup, restore, with every copy that was ever handed out or stood up kept
     * around (clones, backups, items in chests): at every step exactly one of them is the car.
     */
    @Test
    void ofEveryCopyEverMadeExactlyOneIsTheCar() {
        Random rnd = new Random(20261222);
        for (int run = 0; run < 200; run++) {
            CarRegistry r = new CarRegistry();
            Entry e = r.create(A, "a", "quad", 4, 9, 30, 2);
            List<Copy> copies = new ArrayList<>();
            copies.add(new Copy(e.id, e.gen, State.ITEM));
            for (int step = 0; step < 60; step++) {
                Copy c = copies.get(rnd.nextInt(copies.size()));  // someone uses some copy, old or new
                switch (rnd.nextInt(4)) {
                    case 0 -> {
                        if (r.place(c.id, c.gen, rnd.nextBoolean() ? A : B, "x", 1, w -> true) == Verdict.OK) copies.add(new Copy(e.id, e.gen, State.PLACED));
                    }
                    case 1 -> {
                        if (r.pickup(c.id, c.gen) == Verdict.OK) copies.add(new Copy(e.id, e.gen, State.ITEM));
                    }
                    case 2 -> {
                        r.restore(e.id);
                        copies.add(new Copy(e.id, e.gen, State.ITEM));
                    }
                    default -> assertEquals(Verdict.LIMIT == r.place(c.id, c.gen, A, "x", 0, w -> true), r.check(c.id, c.gen, State.ITEM) == Verdict.OK,
                            "a refused place refuses the one good item only for the limit");
                }
                assertEquals(1, valid(r, copies), "run " + run + " step " + step + ": " + copies);
            }
        }
    }
}
