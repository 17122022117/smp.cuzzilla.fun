package fun.cuzzilla.smp.polish.core;

/**
 * Every number of the cars' survival layer that is a formula (docs/CARS-PLAN.md § Numbers): damage, fuel, health, the
 * chunk-ahead governor, pushing. Pure, so the table can be pinned in tests. Speeds are blocks/s, health is the car's own.
 */
public final class CarRules {
    private CarRules() {
    }

    // ---- crashes

    /** Car health lost to a hit that changed its velocity by this much: (Δv − 8)² × 0.15 above 8. */
    public static double crashDamage(double deltaV) {
        double over = Math.max(0, deltaV - 8);
        return over * over * 0.15;
    }

    /** What a crash does to someone inside: (Δv − 15) × 0.5, never taking them below one heart (a crash can't kill). */
    public static double occupantDamage(double deltaV, double health) {
        double d = Math.max(0, deltaV - 15) * 0.5;
        return Math.max(0, Math.min(d, health - 2));
    }

    // ---- ramming

    /** Damage to who is hit at this speed (relative to them): max(0, v − 5)² × 0.05 × the car's ram multiplier. */
    public static double ramDamage(double speed, double multiplier) {
        double over = Math.max(0, speed - 5);
        return over * over * 0.05 * multiplier;
    }

    /** A pet or a villager is only hurt above 12, and never more than one hit of a diamond sword (7). */
    public static double ramTame(double speed, double multiplier) {
        return speed <= 12 ? 0 : Math.min(7, ramDamage(speed, multiplier));
    }

    /** Knockback in blocks per tick, sideways: proportional to the speed (27 b/s ≈ a 1.6 shove), and the hop with it. */
    public static double ramKnock(double speed) {
        return Math.min(1.8, speed * 0.06);
    }

    public static double ramHop(double speed) {
        return Math.min(0.5, 0.15 + speed * 0.012);
    }

    // ---- fuel

    /** Tank units one item gives (0 = not a fuel). */
    public static int fuelUnits(String item) {
        return switch (item) {
            case "coal", "charcoal" -> 1;
            case "blaze_rod" -> 2;
            case "coal_block" -> 9;
            default -> 0;
        };
    }

    /**
     * How many of a stack go into the tank: as many as fit whole, and one more coal when at least half of it still fits
     * (so a tank can be filled to the top without a coal block being wasted on a nearly full one).
     */
    public static int fuelTake(double fuel, double tank, int units, int have) {
        if (units <= 0 || have <= 0) {
            return 0;
        }
        double room = tank - fuel;
        int n = (int) Math.floor(room / units + 1e-9);
        if (units == 1 && room - n >= 0.5) {
            n++;
        }
        return Math.max(0, Math.min(have, n));
    }

    // ---- health

    /** Below a quarter of its health a car only reaches 80 % of its top speed. */
    public static double healthSpeed(double health, double most) {
        return health < most * 0.25 ? 0.8 : 1;
    }

    /** 0 fine, 1 smoking (below half), 2 bad (below a quarter), 3 wrecked. */
    public static int smoke(double health, double most) {
        return health <= 0 ? 3 : health < most * 0.25 ? 2 : health < most * 0.5 ? 1 : 0;
    }

    // ---- the chunk-ahead governor

    /** Blocks ahead of a moving car that must be there, and the speed it comes down to when they are not. */
    public static final double AHEAD = 48, SLOWEST = 12;

    /**
     * The next top-speed factor: towards SLOWEST/top while the land ahead is missing, back to 1 once it is there, eased
     * over a second either way. A cap, never a brake (the physics stops pulling above it).
     */
    public static double governor(double now, boolean clear, double topSpeed, double dt) {
        double low = Math.min(1, SLOWEST / topSpeed);
        double step = (1 - low) * dt;
        return clear ? Math.min(1, now + step) : Math.max(low, now - step);
    }

    /** The chunks (packed x, z) a car at (x, z) heading along (vx, vz) will reach within AHEAD blocks, its own first. */
    public static long[] chunksAhead(double x, double z, double vx, double vz) {
        double v = Math.sqrt(vx * vx + vz * vz);
        if (v < 1e-9) {
            return new long[] {chunk(x, z)};
        }
        long[] out = new long[14];
        int n = 0;
        for (double d = 0; d <= AHEAD; d += 4) {
            long c = chunk(x + vx / v * d, z + vz / v * d);
            if (n == 0 || out[n - 1] != c) {
                out[n++] = c;
            }
        }
        return java.util.Arrays.copyOf(out, n);
    }

    private static long chunk(double x, double z) {
        return (long) ((int) Math.floor(x) >> 4) << 32 | ((int) Math.floor(z) >> 4) & 0xffffffffL;
    }

    public static int chunkX(long c) {
        return (int) (c >> 32);
    }

    public static int chunkZ(long c) {
        return (int) c;
    }

    // ---- pushing by hand

    /** Walking pace. */
    public static final double PUSH_SPEED = 1.5;

    /**
     * The force (N) along the car's length one or more people pushing it give, for a car now rolling at {@code v} that way.
     * Enough to get it over rolling resistance on flat ground, none above walking pace; not enough for a real slope.
     */
    public static double pushForce(double mass, double v) {
        return mass * Math.max(0, Math.min(2.5, (PUSH_SPEED - v) * 5));
    }

    // ---- which wheel

    /** The wheel nearest to a point, both in the car's frame (x left, z forward); {@code wheels} = x, z per wheel. -1 = none within reach. */
    public static int nearestWheel(double[][] wheels, double x, double z, double reach) {
        int best = -1;
        double d = reach * reach;
        for (int i = 0; i < wheels.length; i++) {
            double dx = wheels[i][0] - x, dz = wheels[i][1] - z, q = dx * dx + dz * dz;
            if (q <= d) {
                d = q;
                best = i;
            }
        }
        return best;
    }
}
