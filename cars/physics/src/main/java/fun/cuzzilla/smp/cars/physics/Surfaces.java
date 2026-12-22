package fun.cuzzilla.smp.cars.physics;

/**
 * Per-surface grip, rolling resistance and speed factor, indexed by surface id. The caller maps blocks to ids (the server
 * and the client must use the same table: it ships in the car config). Roads make cars faster (owner 2026-12-21): on a
 * road surface the governor allows {@link CarSpec#topSpeed}, elsewhere the car's own off-road figure
 * {@link CarSpec#offRoadTopSpeed} times the surface's factor (sand, gravel, snow ×0.85: C0's table).
 */
public final class Surfaces {
    /** One surface's numbers. */
    public static final class Surface {
        public final String name;
        /** Multiplies the tyre's friction coefficient (asphalt-like = 1). */
        public final double grip;
        /** Rolling resistance coefficient (force = coeff × wheel load). */
        public final double rolling;
        /** A road block: the governor allows the car's road top speed here. */
        public final boolean road;
        /** Off the road: the fraction of the car's {@link CarSpec#offRoadTopSpeed} allowed here (grass = 1). */
        public final double topSpeedFactor;
        /** Multiplies tyre wear (road 0.8, gravel/sand 1.5: survival targets, docs/CARS-PLAN.md § Survival units). */
        public final double wear;

        public Surface(String name, boolean road, double grip, double rolling, double topSpeedFactor, double wear) {
            this.name = name;
            this.road = road;
            this.grip = grip;
            this.rolling = rolling;
            this.topSpeedFactor = topSpeedFactor;
            this.wear = wear;
        }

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
        // grass/road top speed ≈ 0.82 for every tier (18/22, 22/27, 25/30 blocks/s). Grip: roads clearly faster in a
        // corner too (owner): open ground under three quarters of a road (grass 0.72: 0.65 made grass launches and
        // turn-in dull, 0.75 left the prospector cornering 0.85 of its road figure), loose ground less (gravel, sand,
        // mud), snow and ice least; stone and planks near a road
        return new Surfaces(
                new Surface("ground", false, 0.95, 0.020, 1.00, 1.0),
                new Surface("road", true, 1.00, 0.012, 1.00, 0.8),   // concrete, asphalt-like blocks, dirt path, smooth stone
                new Surface("grass", false, 0.72, 0.030, 1.00, 1.0),
                new Surface("dirt", false, 0.76, 0.030, 1.00, 1.0),
                new Surface("sand", false, 0.58, 0.080, 0.85, 1.5),
                new Surface("gravel", false, 0.66, 0.045, 0.85, 1.5),
                new Surface("snow", false, 0.45, 0.050, 0.85, 0.7),
                new Surface("ice", false, 0.18, 0.010, 1.00, 0.3),
                new Surface("stone", false, 0.90, 0.020, 1.00, 1.1),
                new Surface("wood", false, 0.90, 0.018, 1.00, 0.9),
                new Surface("mud", false, 0.50, 0.090, 0.70, 1.2));
    }
}
