package fun.cuzzilla.smp.polish.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Which cars exist (docs/CARS-PLAN.md § No dupes). The registry is the one authority: it holds every car's owner, whether
 * it is an item or stands in the world, and everything it is worth (health, fuel, tyres, paint, trunk). An item or an
 * entity only names a car and a generation; the generation goes up on every place, pickup and restore, so of any two
 * copies (a creative clone, a restored backup, a crash between two steps) only the newest is a car.
 */
public final class CarRegistry {
    public enum State { ITEM, PLACED }

    public enum Verdict { OK, UNKNOWN, STALE, LIMIT }

    /** One car. Mutable; the registry's owner saves after every change. */
    public static final class Entry {
        public final int id;
        /**
         * Whose car it is: whoever placed it last (owner 2026-12-22: a car item is tradeable, the item carries no owner).
         * The builder until it is first placed; while it is an item again, the one who picked it up (owed items and
         * mail go to them).
         */
        public UUID owner;
        public String ownerName, model;
        public State state = State.ITEM;
        public int gen = 1;
        public double health, fuel;
        public double[] wear;
        public int paint, radio;
        /** Placed: where, and the physics' exact state (null = stands fresh at x y z yaw, the model origin). */
        public String world = "";
        public double x, y, z;
        public float yaw;
        public byte[] exact;
        /** Trunk slots, each an item's own bytes (null = empty). */
        public byte[][] trunk;
        /**
         * An item its owner has yet to get for sure: set before the item is handed over, cleared once the player's data
         * with it is on disk. Still set at the owner's next login (a crash in between, a car that fell into the void) =
         * they get the car then, one generation on, so an item that did make it is worth nothing.
         */
        public boolean owed;
        /** Blocks driven in its life (the dashboard's odometer). */
        public double odometer;

        public Entry(int id, UUID owner, String ownerName, String model, int wheels, int trunkSlots) {
            this.id = id;
            this.owner = owner;
            this.ownerName = ownerName;
            this.model = model;
            this.wear = new double[wheels];
            this.trunk = new byte[trunkSlots][];
        }
    }

    private final Map<Integer, Entry> cars = new LinkedHashMap<>();
    private int next = 1;

    /** A car just built: an item in its first generation. */
    public Entry create(UUID owner, String ownerName, String model, int wheels, int trunkSlots, double health, double fuel) {
        Entry e = new Entry(next++, owner, ownerName, model, wheels, trunkSlots);
        e.health = health;
        e.fuel = fuel;
        cars.put(e.id, e);
        return e;
    }

    /** From the file. */
    public void put(Entry e) {
        cars.put(e.id, e);
        next = Math.max(next, e.id + 1);
    }

    /** Ids are never given out twice, also not after the highest car is gone. */
    public int next() {
        return next;
    }

    public void next(int n) {
        next = Math.max(next, n);
    }

    public Entry get(int id) {
        return cars.get(id);
    }

    public Collection<Entry> all() {
        return cars.values();
    }

    public void remove(int id) {
        cars.remove(id);
    }

    /** Only cars in the worlds that are there count (a car left in the test world doesn't use up a season slot). */
    public int placedBy(UUID owner, java.util.function.Predicate<String> world) {
        int n = 0;
        for (Entry e : cars.values()) {
            if (e.state == State.PLACED && e.owner.equals(owner) && world.test(e.world)) {
                n++;
            }
        }
        return n;
    }

    /** Is this copy (an item, or an entity) the car? */
    public Verdict check(int id, int gen, State as) {
        Entry e = cars.get(id);
        if (e == null) {
            return Verdict.UNKNOWN;
        }
        return e.gen == gen && e.state == as ? Verdict.OK : Verdict.STALE;
    }

    /** An item is being put down by its owner of record (tests, restores). */
    public Verdict place(int id, int gen, int limit, java.util.function.Predicate<String> world) {
        Entry e = cars.get(id);
        return place(id, gen, e == null ? null : e.owner, e == null ? null : e.ownerName, limit, world);
    }

    /**
     * An item is being put down by {@code by}: OK = the registry says placed, one generation on, the car is theirs and
     * counts against their limit, and the item is worth nothing now.
     */
    public Verdict place(int id, int gen, UUID by, String byName, int limit, java.util.function.Predicate<String> world) {
        Verdict v = check(id, gen, State.ITEM);
        if (v != Verdict.OK) {
            return v;
        }
        Entry e = cars.get(id);
        if (placedBy(by, world) >= limit) {
            return Verdict.LIMIT;
        }
        e.owner = by;
        e.ownerName = byName;
        e.state = State.PLACED;
        e.gen++;
        return Verdict.OK;
    }

    /** The placed car turns into an item (picked up, or taken out of the world by us). */
    public Verdict pickup(int id, int gen) {
        Verdict v = check(id, gen, State.PLACED);
        if (v == Verdict.OK) {
            toItem(cars.get(id));
        }
        return v;
    }

    /** Whatever happened to it: from now on the item of this new generation is the car, every other copy is not. */
    public Entry restore(int id) {
        Entry e = cars.get(id);
        if (e != null) {
            toItem(e);
        }
        return e;
    }

    /** Cars waiting for this owner. */
    public List<Entry> owed(UUID owner) {
        List<Entry> out = new ArrayList<>();
        for (Entry e : cars.values()) {
            if (e.owed && e.state == State.ITEM && e.owner.equals(owner)) {
                out.add(e);
            }
        }
        return out;
    }

    private static void toItem(Entry e) {
        e.state = State.ITEM;
        e.gen++;
        e.exact = null;
        e.world = "";
    }

    /** Placed cars standing in a chunk (they are stood up when it loads). */
    public List<Entry> placedIn(String world, int cx, int cz) {
        List<Entry> out = new ArrayList<>();
        for (Entry e : cars.values()) {
            if (e.state == State.PLACED && e.world.equals(world) && (int) Math.floor(e.x) >> 4 == cx && (int) Math.floor(e.z) >> 4 == cz) {
                out.add(e);
            }
        }
        return out;
    }
}
