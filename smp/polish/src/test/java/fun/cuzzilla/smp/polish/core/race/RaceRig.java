package fun.cuzzilla.smp.polish.core.race;

import com.google.gson.Gson;
import fun.cuzzilla.smp.cars.net.CarBlocks;
import fun.cuzzilla.smp.cars.physics.CarGeometry;
import fun.cuzzilla.smp.cars.physics.CarInput;
import fun.cuzzilla.smp.cars.physics.CarSim;
import fun.cuzzilla.smp.cars.physics.CarSpec;
import fun.cuzzilla.smp.cars.physics.CarState;
import fun.cuzzilla.smp.cars.physics.Cars;
import fun.cuzzilla.smp.cars.physics.GridWorld;
import fun.cuzzilla.smp.cars.physics.Shapes;
import fun.cuzzilla.smp.cars.physics.Surfaces;
import fun.cuzzilla.smp.cars.physics.Vec3;
import fun.cuzzilla.smp.cars.physics.World;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Headless racing on the real cars physics core (read only): the cars' specs (the private pack geometry when
 * SMP_CARS_GEOMETRY / -Dcars.geometry / smp/private/cars-geometry.json is there, else the generic launch cars), a
 * {@link World} over a {@link BuiltTrack}'s blocks, a racing line and a pure-pursuit driver.
 */
final class RaceRig {
    private RaceRig() {
    }

    // ------------------------------------------------------------------ cars

    static final Map<String, List<String>> CLASS_CARS = Map.of(
            "sport", List.of("thunderclap", "vandal"),
            "road", List.of("diplomat", "diplomat_estate", "highwayman", "cagouille"),
            "offroad", List.of("quad", "crocodile", "prospector"),
            "heavy", List.of("hippo", "longhauler"));

    /** The cars a track allows: every car of its classes (one-make adds none by itself), in the launch table's order. */
    static List<String> carsFor(TrackSpec spec) {
        List<String> out = new ArrayList<>();
        for (String id : Cars.IDS) {
            for (String c : spec.classes) {
                if (CLASS_CARS.getOrDefault(c, List.of()).contains(id) && !out.contains(id)) out.add(id);
            }
        }
        return out;
    }

    private static Map<String, ?> pack;
    private static boolean looked;
    private static final Map<String, byte[]> SPECS = new LinkedHashMap<>();

    static Path geometryFile() {
        String env = System.getenv("SMP_CARS_GEOMETRY");
        if (env != null && !env.isBlank() && Files.isRegularFile(Path.of(env))) return Path.of(env);
        String prop = System.getProperty("cars.geometry");
        if (prop != null && Files.isRegularFile(Path.of(prop))) return Path.of(prop);
        for (Path d = Path.of("").toAbsolutePath(); d != null; d = d.getParent()) {
            Path p = d.resolve("smp/private/cars-geometry.json");
            if (Files.isRegularFile(p)) return p;
        }
        return null;
    }

    /** True when the private pack geometry is loaded (the cars players drive), false for the generic cars. */
    @SuppressWarnings("unchecked")
    static synchronized boolean real() {
        if (!looked) {
            looked = true;
            Path f = geometryFile();
            if (f != null) {
                try {
                    Map<String, ?> root = new Gson().fromJson(Files.readString(f), Map.class);
                    pack = (Map<String, ?>) root.get("cars");
                } catch (Exception e) {
                    throw new IllegalStateException("can't read " + f + ": " + e, e);
                }
            }
        }
        return pack != null;
    }

    /** A copy of the race car's spec, as the racing server spawns it. */
    static CarSpec spec(String id) {
        return RaceSpec.of(model(id));
    }

    /** A copy of the model's spec, as it drives on the smp: the server's (CarGeometry.forCar on the pack) or the generic one. */
    @SuppressWarnings("unchecked")
    static synchronized CarSpec model(String id) {
        byte[] b = SPECS.get(id);
        if (b == null) {
            b = (real() ? CarGeometry.forCar(id, (Map<String, ?>) pack.get(id)) : Cars.spec(id)).encode();
            SPECS.put(id, b);
        }
        return CarSpec.decode(b);
    }

    /** Body extent in the model frame: {halfWidth, front (ahead of the model origin), rear (behind it, positive)}. */
    static double[] extent(CarSpec s) {
        double hw = 0, front = -1e9, rear = 1e9;
        for (int i = 0; i < s.body.length; i += 6) {
            hw = Math.max(hw, Math.max(Math.abs(s.body[i]), Math.abs(s.body[i + 3])));
            rear = Math.min(rear, s.body[i + 2]);
            front = Math.max(front, s.body[i + 5]);
        }
        // body boxes are in the car frame around the centre of mass: back to the model origin
        return new double[]{hw, front + s.comZ, -(rear + s.comZ)};
    }

    static double wheelbase(CarSpec s) {
        double lo = 1e9, hi = -1e9;
        for (CarSpec.Wheel w : s.wheels) {
            lo = Math.min(lo, w.z);
            hi = Math.max(hi, w.z);
        }
        return hi - lo;
    }

    // ------------------------------------------------------------------ the world

    /**
     * The track's blocks as the cars see them (void elsewhere): full cubes, bottom slabs and carpets. Read once into
     * arrays (a lap asks for a few hundred thousand cells, and BuiltTrack.blockAt is a synchronized table); shared by
     * every world of the same track, from any thread.
     */
    static final class TrackWorld implements World {
        private static final Map<BuiltTrack, TrackWorld> ALL = new java.util.WeakHashMap<>();
        private static final double[][] SHAPES = {Shapes.EMPTY, Shapes.BOTTOM_SLAB, Shapes.CARPET, Shapes.FULL};
        private final int x0, y0, z0, nx, ny, nz;
        /**
         * A byte a cell, the shape in the low two bits, the surface above them; in cubes of 16 a side, null where all is air
         * (as one array the tracks together took 200 MB of a test process's 512).
         */
        private final byte[][] cubes;
        private final int cx, cy, cz;

        TrackWorld(BuiltTrack t) { this(once(t)); }

        private TrackWorld(TrackWorld had) {
            x0 = had.x0; y0 = had.y0; z0 = had.z0; nx = had.nx; ny = had.ny; nz = had.nz;
            cubes = had.cubes; cx = had.cx; cy = had.cy; cz = had.cz;
        }

        /** Read by the first thread that asks, the others wait: a parallel stream of worlds had every thread read its own copy (out of memory, 12-28). */
        private static TrackWorld once(BuiltTrack t) {
            synchronized (ALL) {
                TrackWorld w = ALL.get(t);
                if (w == null) ALL.put(t, w = new TrackWorld(t, t.bounds()));
                return w;
            }
        }

        private TrackWorld(BuiltTrack t, int[] b) {
            x0 = b[0]; y0 = b[1]; z0 = b[2];
            nx = b[3] - x0 + 1; ny = b[4] - y0 + 1; nz = b[5] - z0 + 1;
            cx = (nx + 15) >> 4; cy = (ny + 15) >> 4; cz = (nz + 15) >> 4;
            cubes = new byte[cx * cy * cz][];
            for (int x = 0; x < nx; x++) {
                for (int z = 0; z < nz; z++) {
                    for (int y = 0; y < ny; y++) {
                        String id = t.blockAt(x0 + x, y0 + y, z0 + z);
                        if (id == null) continue;
                        int f = CarBlocks.surface(id);
                        if (f < 0 || f > 31) throw new IllegalStateException("surface " + f);
                        int c = cube(x, y, z);
                        if (cubes[c] == null) cubes[c] = new byte[4096];
                        cubes[c][in(x, y, z)] = (byte) (f << 2 | (id.endsWith("_slab") ? 1 : id.endsWith("_carpet") ? 2 : 3));
                    }
                }
            }
        }

        private int cube(int x, int y, int z) { return ((x >> 4) * cz + (z >> 4)) * cy + (y >> 4); }

        private static int in(int x, int y, int z) { return (x & 15) << 8 | (z & 15) << 4 | y & 15; }

        /** The cell's byte, 0 for air and outside the track. */
        private int cell(int x, int y, int z) {
            x -= x0; y -= y0; z -= z0;
            if (x < 0 || y < 0 || z < 0 || x >= nx || y >= ny || z >= nz) return 0;
            byte[] c = cubes[cube(x, y, z)];
            return c == null ? 0 : c[in(x, y, z)];
        }

        @Override
        public int shape(int x, int y, int z, double[] out) {
            double[] sh = SHAPES[cell(x, y, z) & 3];
            System.arraycopy(sh, 0, out, 0, sh.length);
            return sh.length / 6;
        }

        @Override
        public int surface(int x, int y, int z) {
            int c = cell(x, y, z);
            return (c & 3) == 0 ? Surfaces.GROUND : c >> 2;
        }

        @Override
        public int fluid(int x, int y, int z) { return FLUID_NONE; }

        @Override
        public double fluidHeight(int x, int y, int z) { return 0; }
    }

    // ------------------------------------------------------------------ the car's grip, measured

    /**
     * What one car can do, measured on flat road with this driver: the steady speed it holds on circles of
     * {@link #RADII} (the lock shrinks with speed and the steering assist caps the lateral, so a tight corner is slower
     * than the lateral grip says), the lateral (m/s²) on the widest one, and straight braking (m/s²).
     */
    record Grip(double lateral, double braking, double top, double[] circle) {
        /** The steady speed for a curvature (1/blocks): interpolated over the measured circles, lateral beyond. */
        double corner(double k) {
            if (k <= 1 / RADII[RADII.length - 1]) return Math.sqrt(lateral / Math.max(k, 1e-6));
            for (int i = RADII.length - 1; i > 0; i--) {
                double k0 = 1 / RADII[i], k1 = 1 / RADII[i - 1];
                if (k <= k1) return circle[i] + (circle[i - 1] - circle[i]) * (k - k0) / (k1 - k0);
            }
            return circle[0] * Math.sqrt(RADII[0] * k > 1 ? 1 / (RADII[0] * k) : 1);
        }
    }

    static final double[] RADII = {8, 11, 15, 20, 30, 45};

    private static final Map<String, Grip> GRIP = new LinkedHashMap<>();

    /** Measures the car's circles and braking once per car (see {@link Grip}). */
    static synchronized Grip grip(String id) {
        Grip g = GRIP.get(id);
        if (g != null) return g;
        CarSpec spec = spec(id);
        GridWorld flat = new GridWorld(Surfaces.ROAD);
        double[] circle = new double[RADII.length];
        for (int i = 0; i < RADII.length; i++) circle[i] = circleSpeed(spec, flat, RADII[i]);
        // lateral from the 30-block circle (index 4): the widest one is top-speed bound for the slow cars
        double radius = RADII[4], best = circle[4];
        double lateral = best * best / radius;
        // braking: 20 b/s straight, full brake
        CarSim sim = new CarSim(spec, Surfaces.standard());
        CarState s = CarState.spawn(spec, new Vec3(0, 0, 0), 0, spec.fuelCapacity);
        int tick = 0;
        while (s.speed() < 20 && tick++ < 400) sim.tick(s, CarInput.of(1, 0, 0, false), flat);
        double v0 = s.speed(), z0 = s.pz;
        for (int k = 0; k < 400 && s.speed() > 0.3; k++) sim.tick(s, CarInput.of(0, 1, 0, false), flat);
        double braking = v0 * v0 / (2 * Math.max(1, s.pz - z0));
        g = new Grip(lateral, braking, spec.topSpeed, circle);
        GRIP.put(id, g);
        return g;
    }

    /** The highest whole speed (b/s) it keeps on a circle of this radius, within 1.5 blocks of it, for 6 s. */
    static double circleSpeed(CarSpec spec, GridWorld flat, double radius) {
        double best = 3;
        for (double v = 4; v < spec.topSpeed; v += 1) {
            CarSim sim = new CarSim(spec, Surfaces.standard());
            CarState s = CarState.spawn(spec, new Vec3(radius, 0, 0), 0, spec.fuelCapacity);
            s.occupied = true;
            for (int tick = 0; tick < 20 * 14; tick++) {
                Vec3 o = origin(spec, s), f = s.rotation().rotate(Vec3.FORWARD);
                // pure pursuit on the circle (centre 0,0; driving with the centre on the left: counter-clockwise from +z)
                double ang = Math.atan2(o.z, o.x) + Math.min(8.0, radius * 0.6) / radius;
                double tx = Math.cos(ang) * radius, tz = Math.sin(ang) * radius;
                sim.tick(s, pursue(spec, s, o, f, tx, tz, tick < 20 * 6 ? Math.min(v, 4 + tick * 0.3) : v), flat);
                if (tick > 20 * 8 && Math.abs(Math.hypot(o.x, o.z) - radius) > 1.5) return best;
            }
            if (s.speed() < v - 1) return best;                     // out of push it stays on the circle, but slower: not a speed it keeps
            best = v;
        }
        return best;
    }

    /** The model origin (rear axle centre, hub height) in the world. */
    static Vec3 origin(CarSpec spec, CarState s) {
        return s.position().sub(s.rotation().rotate(spec.comOffset()));
    }

    /** Yaw-rate damping on the steering (measured on foundry: tighter line tracking, rms 0.70 → 0.63 blocks). */
    static final double DAMP = 0.5;

    /** Steering toward (tx, tz) (pure pursuit from the rear axle) and pedals toward a target speed. */
    static CarInput pursue(CarSpec spec, CarState s, Vec3 o, Vec3 f, double tx, double tz, double vTarget) {
        double dx = tx - o.x, dz = tz - o.z;
        double fl = Math.hypot(f.x, f.z), fx = f.x / fl, fz = f.z / fl;
        double lx = fz, lz = -fx;                                      // left of the heading
        double ahead = dx * fx + dz * fz, left = dx * lx + dz * lz, d2 = dx * dx + dz * dz;
        double k = 2 * left / Math.max(1, d2);                          // curvature to the target, left +
        double v = s.velocity().dot(f);
        // damping: steer against the difference between the curvature the car is turning at (yaw rate / speed; wy > 0
        // turns left) and the one it wants, so the steering lag doesn't swing it across the line
        double kNow = Math.abs(v) > 2 ? s.wy / v : k;
        double tanWanted = -(k + DAMP * (k - kNow)) * wheelbase(spec);   // the car's steer: right +
        double tmax = spec.maxSteerTan * spec.steerSpeedRef / (spec.steerSpeedRef + Math.abs(v));
        double steer = Math.max(-1, Math.min(1, tanWanted / tmax));
        if (ahead < 0) steer = left > 0 ? -1 : 1;
        double throttle = 0, brake = 0;
        if (v < vTarget - 0.4) throttle = Math.min(1, 0.35 + (vTarget - v) * 0.5);
        else if (v > vTarget + 0.4) brake = Math.min(1, (v - vTarget) * 0.35);
        else throttle = 0.3;
        return CarInput.of(throttle, brake, steer, false);
    }
}
