package fun.cuzzilla.smp.cars.physics;

/**
 * Per-surface grip, rolling resistance and speed factor, indexed by surface id. The caller maps blocks to ids (the server
 * and the client must use the same table: it ships in the car config). Roads make cars faster (owner 2026-12-21): a road
 * surface has topSpeedFactor 1, ordinary ground less, so the governor lets a car reach {@link CarSpec#topSpeed} only on
 * roads.
 */
public final class Surfaces {
    /** One surface's numbers. */
    public static final class Surface {
        public final String name;
        /** Multiplies the tyre's friction coefficient (asphalt-like = 1). */
        public final double grip;
        /** Rolling resistance coefficient (force = coeff × wheel load). */
        public final double rolling;
        /** Fraction of {@link CarSpec#topSpeed} the governor allows on this surface (roads = 1). */
        public final double topSpeedFactor;
        /** Multiplies tyre wear (road 0.8, gravel/sand 1.5: survival targets, docs/CARS-PLAN.md § Survival units). */
        public final double wear;

        public Surface(String name, double grip, double rolling, double topSpeedFactor, double wear) {
            this.name = name;
            this.grip = grip;
            this.rolling = rolling;
            this.topSpeedFactor = topSpeedFactor;
            this.wear = wear;
        }

        public boolean road() { return topSpeedFactor >= 1; }
    }

    /** Well-known ids of {@link #standard()}; a caller may define its own table. */
    public static final int GROUND = 0, ROAD = 1, GRASS = 2, DIRT = 3, SAND = 4, GRAVEL = 5, SNOW = 6, ICE = 7,
            STONE = 8, WOOD = 9, MUD = 10;

    private final Surface[] table;

    public Surfaces(Surface... table) {
        if (table.length == 0) throw new IllegalArgumentException("at least the default surface (id 0)");
        this.table = table.clone();
    }

    /** The surface for an id; unknown ids fall back to id 0. */
    public Surface get(int id) { return id >= 0 && id < table.length ? table[id] : table[0]; }

    public int size() { return table.length; }

    /** The default table (tuning starting point; docs/CARS-PLAN.md § Tuning). */
    public static Surfaces standard() {
        // grass/road top speed ≈ 0.82 for every tier (18/22, 22/27, 25/30 blocks/s)
        return new Surfaces(
                new Surface("ground", 0.95, 0.020, 0.82, 1.0),
                new Surface("road", 1.00, 0.012, 1.00, 0.8),   // concrete, asphalt-like blocks, dirt path, smooth stone
                new Surface("grass", 0.85, 0.030, 0.82, 1.0),
                new Surface("dirt", 0.85, 0.030, 0.82, 1.0),
                new Surface("sand", 0.65, 0.080, 0.55, 1.5),
                new Surface("gravel", 0.75, 0.045, 0.72, 1.5),
                new Surface("snow", 0.45, 0.050, 0.62, 0.7),
                new Surface("ice", 0.18, 0.010, 0.85, 0.3),
                new Surface("stone", 0.90, 0.020, 0.85, 1.1),
                new Surface("wood", 0.90, 0.018, 0.90, 0.9),
                new Surface("mud", 0.55, 0.090, 0.45, 1.2));
    }
}
