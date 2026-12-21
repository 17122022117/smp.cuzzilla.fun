package fun.cuzzilla.smp.cars.physics;

/**
 * Tuning aid: drives a scripted scenario on a flat test world and prints one CSV row per tick.
 * {@code ./gradlew -p cars/physics trajectory --args="corner"} (or run {@link #main}); scenarios: accel, brake, corner,
 * drift, grass, reverse.
 */
public final class Trajectory {
    private Trajectory() {}

    /** A flat world at y = 0 (top of the blocks at y = -1), one surface everywhere. */
    public static VoxelWorld flat(int surface) {
        return new VoxelWorld(new VoxelWorld.Blocks() {
            @Override
            public double top(int x, int y, int z) { return y < 0 ? 1 : 0; }

            @Override
            public int surface(int x, int y, int z) { return surface; }
        });
    }

    /** The scripted input for a scenario at tick t. */
    public static CarInput input(String scenario, int t) {
        switch (scenario) {
            case "accel": return CarInput.of(1, 0, 0, false);
            case "brake": return t < 200 ? CarInput.of(1, 0, 0, false) : CarInput.of(0, 1, 0, false);
            case "corner": return t < 120 ? CarInput.of(1, 0, 0, false) : CarInput.of(0.5, 0, 0.6, false);
            case "drift": return t < 140 ? CarInput.of(1, 0, 0, false) : t < 160 ? CarInput.of(1, 0, 0.8, true) : CarInput.of(1, 0, 0.5, false);
            case "grass": return CarInput.of(1, 0, 0, false);
            case "reverse": return t < 40 ? CarInput.of(0, 1, 0, false) : CarInput.of(0, 1, 0, false);
            default: throw new IllegalArgumentException("scenario: accel, brake, corner, drift, grass, reverse");
        }
    }

    /** Runs a scenario for `ticks` ticks and returns the CSV. */
    public static String run(String scenario, int ticks) {
        CarSpec spec = CarSpec.sedan();
        CarSim sim = new CarSim(spec, Surfaces.standard());
        World world = flat("grass".equals(scenario) ? Surfaces.GRASS : Surfaces.ROAD);
        CarState s = CarState.spawn(new Vec3(0.5, 0.7, 0.5), 0, spec.fuelCapacity);
        StringBuilder out = new StringBuilder("t,x,y,z,speed,fwd_speed,yaw_rate,roll_deg_approx,gear,rpm,fuel,wear_rl,slip_rl,impact\n");
        for (int t = 0; t < ticks; t++) {
            sim.tick(s, input(scenario, t), world);
            Quat q = s.rotation();
            Vec3 fwd = q.rotate(Vec3.FORWARD), right = q.rotate(Vec3.RIGHT);
            double roll = right.y * 57.29577951308232;                   // small-angle approximation, for reading only
            out.append(t + 1).append(',').append(f(s.px)).append(',').append(f(s.py)).append(',').append(f(s.pz)).append(',')
                    .append(f(s.speed())).append(',').append(f(s.velocity().dot(fwd))).append(',').append(f(s.wy)).append(',')
                    .append(f(roll)).append(',').append(s.gear).append(',').append(f(s.rpm)).append(',').append(f(s.fuel)).append(',')
                    .append(f(s.wear[CarSpec.RL])).append(',').append(f(s.slip[CarSpec.RL])).append(',').append(f(s.impact)).append('\n');
        }
        return out.toString();
    }

    private static String f(double v) { return String.format(java.util.Locale.ROOT, "%.4f", v); }

    public static void main(String[] args) {
        String scenario = args.length > 0 ? args[0] : "accel";
        int ticks = args.length > 1 ? Integer.parseInt(args[1]) : 400;
        System.out.print(run(scenario, ticks));
    }
}
