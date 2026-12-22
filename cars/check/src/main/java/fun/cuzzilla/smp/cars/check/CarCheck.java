package fun.cuzzilla.smp.cars.check;

import fun.cuzzilla.smp.cars.net.PhysCar;
import fun.cuzzilla.smp.cars.net.Push;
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

/**
 * The determinism check both sides run (docs/CARS-PLAN.md § Driving client): the same class is compiled into the
 * browser client (TeaVM → WebAssembly) and run on the JVM, and every hash must be equal, bit for bit. Nothing here may
 * differ between the two: no floating-point text, no library randomness, no hash-order iteration.
 *
 * <ul>
 * <li>{@link #golden}: the physics core's own golden scenarios (cars/physics DeterminismTest; CarCheckTest pins that
 * these are the very same runs, so the browser is compared with the numbers recorded on HotSpot).</li>
 * <li>{@link #drive}: a long mixed drive of any spec (the real cars' exact spec bytes) over a course with every kind of
 * ground, scripted by an integer generator, hashed every N steps: a difference names the first window it shows in.</li>
 * <li>{@link #pair}: two cars through the net layer's own loop (PhysCar + Push: the core's car-against-car solver), as
 * the driver's client and the server run it while pushing.</li>
 * </ul>
 */
public final class CarCheck {
    private CarCheck() {
    }

    public static final String[] GOLDEN = {"launch", "slalom", "drift", "jump", "crash", "stairs", "truck"};

    private static final long FNV = 0xcbf29ce484222325L, PRIME = 0x100000001b3L;

    private static long hash(long h, byte[] bytes) {
        for (byte b : bytes) {
            h = (h ^ (b & 0xff)) * PRIME;
        }
        return h;
    }

    /** Hexadecimal, 16 digits (no String.format: TeaVM). */
    public static String hex(long v) {
        char[] c = new char[16];
        for (int i = 15; i >= 0; i--) {
            c[i] = "0123456789abcdef".charAt((int) (v & 15));
            v >>>= 4;
        }
        return new String(c);
    }

    public static String hex(byte[] b) {
        char[] c = new char[b.length * 2];
        for (int i = 0; i < b.length; i++) {
            c[2 * i] = "0123456789abcdef".charAt(b[i] >> 4 & 15);
            c[2 * i + 1] = "0123456789abcdef".charAt(b[i] & 15);
        }
        return new String(c);
    }

    public static byte[] unhex(String s) {
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) {
            b[i] = (byte) (Character.digit(s.charAt(2 * i), 16) << 4 | Character.digit(s.charAt(2 * i + 1), 16));
        }
        return b;
    }

    // ------------------------------------------------------------------ the core's golden scenarios

    /** A 45° flight of 10 stairs, a landing, 10 stairs down (CarsTest.stairFlight). */
    static GridWorld stairFlight() {
        GridWorld w = new GridWorld(Surfaces.ROAD);
        for (int k = 0; k < 10; k++) {
            w.fill(-30, k, 10 + k, 30, k, 10 + k, Shapes.stairs(Shapes.SOUTH), Surfaces.STONE);
            if (k > 0) {
                w.fill(-30, 0, 10 + k, 30, k - 1, 10 + k, Shapes.FULL, Surfaces.STONE);
            }
            int d = 40 + (9 - k);
            w.fill(-30, k, d, 30, k, d, Shapes.stairs(Shapes.NORTH), Surfaces.STONE);
            if (k > 0) {
                w.fill(-30, 0, d, 30, k - 1, d, Shapes.FULL, Surfaces.STONE);
            }
        }
        w.fill(-30, 0, 20, 30, 9, 39, Shapes.FULL, Surfaces.STONE);
        return w;
    }

    /** A hill of half steps up, a plateau, and down (CarsTest.slabHill). */
    static GridWorld slabHill() {
        GridWorld w = new GridWorld(Surfaces.ROAD);
        int top = 8;
        for (int k = 1; k <= top; k++) {
            int up = 9 + k, down = 9 + top + 21 + (top - k);
            for (int z : new int[] {up, down}) {
                if (k >= 2) {
                    w.fill(-30, 0, z, 30, k / 2 - 1, z, Shapes.FULL, Surfaces.ROAD);
                }
                if (k % 2 == 1) {
                    w.fill(-30, k / 2, z, 30, k / 2, z, Shapes.BOTTOM_SLAB, Surfaces.ROAD);
                }
            }
        }
        w.fill(-30, 0, 9 + top + 1, 30, top / 2 - 1, 9 + top + 20, Shapes.FULL, Surfaces.ROAD);
        return w;
    }

    private static CarInput goldenInput(int i, int t) {
        switch (i) {
            case 0:
            case 3:
                return CarInput.of(1, 0, 0, false);
            case 1:
                return CarInput.of(0.7, 0, (t / 30) % 2 == 0 ? 1 : -1, false);
            case 2:
                return t < 100 ? CarInput.of(1, 0, 0, false) : CarInput.of(0.8, 0, t < 140 ? 1 : -0.6, t < 110);
            case 4:
                return CarInput.of(1, 0, 0.1, false);
            case 5:
                return CarInput.of(t % 40 < 30 ? 0.6 : 0, 0, 0, false);
            default:
                return CarInput.of(1, 0, t > 200 ? 0.5 : 0, false);
        }
    }

    /**
     * Scenario i of {@link #GOLDEN}, exactly as the core's DeterminismTest runs it: FNV-1a 64 over the exact state after
     * every tick. With {@code every} &gt; 0 also the running hash after every that many ticks (to find where a difference
     * starts); the last entry is always the final hash.
     */
    public static long[] golden(int i, int every) {
        GridWorld world;
        CarSpec spec;
        int ticks;
        switch (i) {
            case 0: spec = CarSpec.sedan(); world = new GridWorld(Surfaces.ROAD); ticks = 200; break;
            case 1: spec = CarSpec.sedan(); world = new GridWorld(Surfaces.GRASS); ticks = 400; break;
            case 2: spec = Cars.spec("thunderclap"); world = new GridWorld(Surfaces.ROAD); ticks = 300; break;
            case 3: {
                spec = CarSpec.sedan();
                world = new GridWorld(Surfaces.ROAD);
                for (int k = 0; k < 4; k++) {
                    world.fill(-4, 0, 30 + 2 * k, 4, k, 31 + 2 * k, k == 3 ? Shapes.BOTTOM_SLAB : Shapes.FULL, Surfaces.ROAD);
                }
                ticks = 260;
                break;
            }
            case 4:
                spec = CarSpec.sedan();
                world = new GridWorld(Surfaces.ROAD).fill(-8, 0, 30, 8, 2, 31, Shapes.FULL, Surfaces.STONE);
                ticks = 200;
                break;
            case 5: spec = Cars.spec("crocodile"); world = stairFlight(); ticks = 300; break;
            default: spec = Cars.spec("longhauler"); world = slabHill(); ticks = 300; break;
        }
        CarSim sim = new CarSim(spec, Surfaces.standard());
        CarState s = CarState.spawn(spec, new Vec3(0.5, 0, 0.5), 0, spec.fuelCapacity);
        int n = every > 0 ? (ticks + every - 1) / every : 1;
        long[] out = new long[n];
        long h = FNV;
        for (int t = 0; t < ticks; t++) {
            sim.tick(s, goldenInput(i, t), world);
            h = hash(h, s.encode());
            if (every > 0 && (t + 1) % every == 0) {
                out[(t + 1) / every - 1] = h;
            }
        }
        out[n - 1] = h;
        return out;
    }

    /** The exact bytes of a launch car's default spec, calibrated here (the calibration itself runs the simulation). */
    public static byte[] spec(String id) {
        return Cars.spec(id).encode();
    }

    // ------------------------------------------------------------------ the long mixed drive

    /** Half the course's side: beyond it nothing is loaded (a wall, as at the edge of a client's view). */
    static final int EDGE = 96;

    /**
     * A course with every kind of ground a car meets, repeated every 32 blocks: surfaces, half steps, a stair flight, a
     * kerb, posts, a wall, a pane, carpet, a pit, water and lava; not loaded past ±{@link #EDGE}.
     */
    public static GridWorld course() {
        GridWorld w = new GridWorld(Surfaces.ROAD);
        w.loadedRadius = EDGE;
        int[] ground = {Surfaces.GRASS, Surfaces.SAND, Surfaces.ICE, Surfaces.GRAVEL, Surfaces.SNOW, Surfaces.MUD, Surfaces.DIRT, Surfaces.STONE,
                Surfaces.WOOD};
        int n = 0;
        for (int cx = -EDGE; cx < EDGE; cx += 32) {
            for (int cz = -EDGE; cz < EDGE; cz += 32, n++) {
                // a patch of another ground, level with the road (the top cell of the floor)
                w.fill(cx + 2, -1, cz + 2, cx + 13, -1, cz + 13, Shapes.FULL, ground[n % ground.length]);
                switch (n % 6) {
                    case 0:                                  // a hill of half steps, three high
                        for (int k = 1; k <= 6; k++) {
                            for (int z : new int[] {cz + 15 + k, cz + 30 - k}) {
                                if (k >= 2) {
                                    w.fill(cx + 16, 0, z, cx + 26, k / 2 - 1, z, Shapes.FULL, Surfaces.ROAD);
                                }
                                if (k % 2 == 1) {
                                    w.fill(cx + 16, k / 2, z, cx + 26, k / 2, z, Shapes.BOTTOM_SLAB, Surfaces.ROAD);
                                }
                            }
                        }
                        w.fill(cx + 16, 0, cz + 22, cx + 26, 2, cz + 23, Shapes.FULL, Surfaces.ROAD);
                        break;
                    case 1:                                  // stairs up to a platform, a drop behind it
                        for (int k = 0; k < 4; k++) {
                            w.fill(cx + 16, k, cz + 16 + k, cx + 24, k, cz + 16 + k, Shapes.stairs(Shapes.SOUTH), Surfaces.STONE);
                            if (k > 0) {
                                w.fill(cx + 16, 0, cz + 16 + k, cx + 24, k - 1, cz + 16 + k, Shapes.FULL, Surfaces.STONE);
                            }
                        }
                        w.fill(cx + 16, 0, cz + 20, cx + 24, 3, cz + 25, Shapes.FULL, Surfaces.STONE);
                        break;
                    case 2:                                  // a kerb, a carpet, posts and a pane
                        w.fill(cx + 16, 0, cz + 18, cx + 28, 0, cz + 18, Shapes.BOTTOM_SLAB, Surfaces.STONE);
                        w.fill(cx + 16, 0, cz + 21, cx + 28, 0, cz + 21, Shapes.CARPET, Surfaces.WOOD);
                        w.set(cx + 18, 0, cz + 25, Shapes.FENCE_POST, Surfaces.WOOD);
                        w.set(cx + 22, 0, cz + 25, Shapes.WALL_POST, Surfaces.STONE);
                        w.fill(cx + 25, 0, cz + 25, cx + 27, 0, cz + 25, Shapes.PANE_X, Surfaces.STONE);
                        w.set(cx + 20, 0, cz + 28, Shapes.TRAPDOOR_BOTTOM, Surfaces.WOOD);
                        break;
                    case 3:                                  // a wall with a gap, and a block to clip
                        w.fill(cx + 16, 0, cz + 20, cx + 21, 2, cz + 20, Shapes.FULL, Surfaces.STONE);
                        w.fill(cx + 25, 0, cz + 20, cx + 29, 2, cz + 20, Shapes.FULL, Surfaces.STONE);
                        w.block(cx + 23, 0, cz + 27, Surfaces.STONE);
                        w.set(cx + 18, 0, cz + 27, Shapes.TOP_SLAB, Surfaces.STONE);
                        break;
                    case 4:                                  // a pool: a pit two deep, water in it (one flowing edge)
                        for (int x = cx + 17; x <= cx + 26; x++) {
                            for (int z = cz + 17; z <= cz + 26; z++) {
                                w.air(x, -1, z);
                                w.air(x, -2, z);
                            }
                        }
                        w.fluid(cx + 17, -2, cz + 17, cx + 26, -2, cz + 26, World.FLUID_WATER, 1.0);
                        w.fluid(cx + 17, -1, cz + 17, cx + 26, -1, cz + 25, World.FLUID_WATER, 1.0);
                        w.fluid(cx + 17, -1, cz + 26, cx + 26, -1, cz + 26, World.FLUID_WATER, 0.625);
                        break;
                    default:                                 // a ditch one deep, a puddle of lava, shallow water on the road
                        for (int x = cx + 16; x <= cx + 28; x++) {
                            w.air(x, -1, cz + 19);
                            w.air(x, -1, cz + 20);
                        }
                        w.air(cx + 20, -1, cz + 26);
                        w.fluid(cx + 20, -1, cz + 26, cx + 20, -1, cz + 26, World.FLUID_LAVA, 1.0);
                        w.fluid(cx + 23, 0, cz + 24, cx + 27, 0, cz + 28, World.FLUID_WATER, 0.25);
                        break;
                }
            }
        }
        return w;
    }

    /**
     * The script: an integer generator (the same 64-bit arithmetic everywhere) picks new controls every 0.2 to 1.5 s,
     * mostly on the pedal. It looks at the car (comparisons only): stuck for 3 s, it backs out for 2 s on full lock;
     * every 30 s a car that lies on its roof, sits in a pit or stands still is put back on a lane somewhere else.
     */
    private static final class Script {
        private long seed;
        private int left, stuck, backing;
        private CarInput now = CarInput.NONE;

        Script(long seed) {
            this.seed = seed;
        }

        int next(int bound) {
            seed = seed * 6364136223846793005L + 1442695040888963407L;
            return (int) ((seed >>> 33) % bound);
        }

        CarInput step(CarState s) {
            stuck = s.speed() < 0.5 ? stuck + 1 : 0;
            if (backing > 0) {
                backing--;
                return now;
            }
            if (stuck > 360) {
                stuck = 0;
                backing = 240;
                left = 0;
                now = new CarInput(0, 255, next(2) == 0 ? -127 : 127, false);
                return now;
            }
            if (left-- > 0) {
                return now;
            }
            left = 24 + next(160);
            int kind = next(16);
            int steer = next(255) - 127;
            if (kind < 7) {                                  // on the pedal, some steering
                now = new CarInput(128 + next(128), 0, kind < 3 ? 0 : steer, false);
            } else if (kind < 10) {                          // flat out, sometimes on full lock
                now = new CarInput(255, 0, kind == 9 ? (steer < 0 ? -127 : 127) : steer / 4, false);
            } else if (kind < 11) {                          // braking (and reversing, held long enough)
                now = new CarInput(0, 64 + next(192), steer / 2, false);
            } else if (kind < 12) {                          // handbrake turn
                now = new CarInput(next(256), 0, steer, true);
            } else if (kind < 13) {                          // both pedals
                now = new CarInput(255, 255, steer, false);
            } else if (kind < 15) {                          // coasting
                now = new CarInput(0, 0, steer, false);
            } else {                                         // hands off
                now = CarInput.NONE;
            }
            return now;
        }

        /** Every 30 s: a car that got nowhere starts again on a lane of another tile (plain assignments: exact). */
        void rescue(CarState s, int t, double restY) {
            if (t % 3600 != 0 || !(s.overturned() || s.py < restY - 0.75 || s.speed() < 0.5)) {
                return;
            }
            int tiles = 2 * EDGE / 32;
            s.px = -EDGE + 32 * next(tiles) + 14.5 + next(2);
            s.pz = -EDGE + 32 * next(tiles) + 2.5 + next(10);
            s.py = restY + 0.25;
            s.vx = s.vy = s.vz = s.wx = s.wy = s.wz = 0;
            if (s.overturned()) {
                s.qw = 1;
                s.qx = s.qy = s.qz = 0;
            }
            s.asleep = false;
        }
    }

    /**
     * A drive of {@code steps} physics steps (1/120 s) over {@link #course} with the car of these exact spec bytes:
     * out[0] = the hash of the spawned state, out[k] = the running hash after k × every steps. Fuel, wear and the
     * server-owned scales are changed on the way, as the server does.
     */
    public static long[] drive(byte[] specBytes, long seed, int steps, int every) {
        return drive(specBytes, seed, steps, every, null);
    }

    /** The exact state bytes at the end of the same drive (to see which number differs first, when one does). */
    public static byte[] driveState(byte[] specBytes, long seed, int steps) {
        byte[][] end = new byte[1][];
        drive(specBytes, seed, steps, Math.max(1, steps), end);
        return end[0];
    }

    private static long[] drive(byte[] specBytes, long seed, int steps, int every, byte[][] end) {
        CarSpec spec = CarSpec.decode(specBytes);
        GridWorld world = course();
        CarSim sim = new CarSim(spec, Surfaces.standard());
        // (yaw 0: a turned spawn takes sines, which only the server computes; the car turns by driving)
        CarState s = CarState.spawn(spec, new Vec3(14.5, 0, 0.5), 0, spec.fuelCapacity);
        s.occupied = true;
        double restY = s.py;
        Script script = new Script(seed);
        long[] out = new long[1 + steps / every];
        long h = hash(FNV, s.encode());
        out[0] = h;
        for (int t = 1; t <= steps; t++) {
            if (t % 7200 == 0) {                             // each minute: what the server owns changes
                int k = t / 7200;
                s.powerScale = k % 3 == 1 ? 0.6 : 1;
                s.topSpeedScale = k % 4 == 2 ? 0.5 : 1;
                s.flatMask = k % 5 == 3 ? 1 << (k % s.wheels) : 0;
                if (k % 6 == 5) {
                    s.fuel = 0.001;                          // runs dry, then is filled again
                } else if (s.fuel < 0.01) {
                    s.fuel = spec.fuelCapacity;
                }
            }
            script.rescue(s, t, restY);
            sim.substep(s, script.step(s), world);
            h = hash(h, s.encode());
            if (t % every == 0) {
                out[t / every] = h;
            }
        }
        if (end != null) {
            end[0] = s.encode();
        }
        return out;
    }

    /**
     * What the same drive as {@link #drive} meets (tests: that equal hashes mean something): surfaces under the wheels,
     * impacts, steps airborne, steps in fluid, steps in reverse, gears used, blocks covered.
     */
    public static int[] coverage(byte[] specBytes, long seed, int steps) {
        CarSpec spec = CarSpec.decode(specBytes);
        GridWorld world = course();
        CarSim sim = new CarSim(spec, Surfaces.standard());
        CarState s = CarState.spawn(spec, new Vec3(14.5, 0, 0.5), 0, spec.fuelCapacity);
        s.occupied = true;
        double restY = s.py;
        double[] box = new double[6 * World.MAX_BOXES];
        Script script = new Script(seed);
        int surfaces = 0, gears = 0, impacts = 0, air = 0, fluid = 0, reverse = 0;
        double dist = 0;
        boolean hitting = false;
        for (int t = 1; t <= steps; t++) {
            double x = s.px, z = s.pz;
            script.rescue(s, t, restY);
            sim.substep(s, script.step(s), world);
            double moved = Math.sqrt((s.px - x) * (s.px - x) + (s.pz - z) * (s.pz - z));
            dist += moved < 2 ? moved : 0;                   // (a rescue is not driving)
            int bx = (int) Math.floor(s.px), bz = (int) Math.floor(s.pz);
            for (int y = (int) Math.floor(s.py); y >= (int) Math.floor(s.py) - 3 && !s.airborne; y--) {
                if (world.shape(bx, y, bz, box) > 0) {
                    surfaces |= 1 << world.surface(bx, y, bz);
                    break;
                }
            }
            gears |= 1 << (s.gear + 1);
            if (s.impact > 1 && !hitting) {
                impacts++;
            }
            hitting = s.impact > 1;
            air += s.airborne ? 1 : 0;
            fluid += s.fluidDepth > 0 ? 1 : 0;
            reverse += s.gear < 0 ? 1 : 0;
        }
        return new int[] {Integer.bitCount(surfaces), impacts, air, fluid, reverse, Integer.bitCount(gears), (int) dist};
    }

    /**
     * Two cars in the net layer's own loop (PhysCar + Push, the core's CarPair inside): car A is driven by the script
     * and starts behind car B, which stands with nothing pressed; hashed like {@link #drive}, both cars' bytes.
     */
    public static long[] pair(byte[] specA, byte[] specB, long seed, int steps, int every) {
        CarSpec a = CarSpec.decode(specA), b = CarSpec.decode(specB);
        GridWorld world = new GridWorld(Surfaces.ROAD);
        world.loadedRadius = 48;
        world.fill(-6, 0, 30, 6, 1, 30, Shapes.FULL, Surfaces.STONE);
        Surfaces surfaces = Surfaces.standard();
        PhysCar[] cars = {
                new PhysCar(new CarSim(a, surfaces), world, CarState.spawn(a, new Vec3(0.5, 0, 0.5), 0, a.fuelCapacity)),
                new PhysCar(new CarSim(b, surfaces), world, CarState.spawn(b, new Vec3(0.9, 0, 12.5), 20, b.fuelCapacity))};
        fun.cuzzilla.smp.cars.net.CarSpec[] specs = {PhysCar.netSpec(a), PhysCar.netSpec(b)};
        int[] inputs = new int[2];
        Push push = new Push();
        Script script = new Script(seed);
        long[] out = new long[1 + steps / every];
        long h = hash(hash(FNV, cars[0].save()), cars[1].save());
        out[0] = h;
        for (int t = 1; t <= steps; t++) {
            CarInput in = script.step(cars[0].state());
            if (t < 480) {
                in = new CarInput(255, 0, 0, false);         // straight into it first
            }
            push.step(cars, specs, inputs, 2, in.pack());
            h = hash(hash(h, cars[0].save()), cars[1].save());
            if (t % every == 0) {
                out[t / every] = h;
            }
        }
        return out;
    }

    public static String join(long[] hashes) {
        StringBuilder sb = new StringBuilder();
        for (long v : hashes) {
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(hex(v));
        }
        return sb.toString();
    }

    /** One request line → its answer: "golden i every", "spec id", "drive spechex seed steps every", "drivestate spechex
     * seed steps", "pair spechexA spechexB seed steps every" (the browser hook and the JVM runner both call this). */
    public static String answer(String line) {
        String[] p = line.split(" ");
        switch (p[0]) {
            case "golden":
                return join(golden(Integer.parseInt(p[1]), Integer.parseInt(p[2])));
            case "spec":
                return hex(spec(p[1]));
            case "drive":
                return join(drive(unhex(p[1]), Long.parseLong(p[2]), Integer.parseInt(p[3]), Integer.parseInt(p[4])));
            case "drivestate":
                return hex(driveState(unhex(p[1]), Long.parseLong(p[2]), Integer.parseInt(p[3])));
            case "pair":
                return join(pair(unhex(p[1]), unhex(p[2]), Long.parseLong(p[3]), Integer.parseInt(p[4]), Integer.parseInt(p[5])));
            default:
                return "?";
        }
    }
}
