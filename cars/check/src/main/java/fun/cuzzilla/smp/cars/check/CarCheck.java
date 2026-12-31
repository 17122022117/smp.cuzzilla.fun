package fun.cuzzilla.smp.cars.check;

import fun.cuzzilla.smp.cars.net.PhysCar;
import fun.cuzzilla.smp.cars.net.Push;
import fun.cuzzilla.smp.cars.physics.CarInput;
import fun.cuzzilla.smp.cars.physics.CarSim;
import fun.cuzzilla.smp.cars.physics.CarSpec;
import fun.cuzzilla.smp.cars.physics.CarState;
import fun.cuzzilla.smp.cars.physics.Cars;
import fun.cuzzilla.smp.cars.physics.GridWorld;
import fun.cuzzilla.smp.cars.physics.M;
import fun.cuzzilla.smp.cars.physics.Quat;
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
     * every 30 s a car that lies on its roof or its side, sits in a pit or stands still is put back on a lane somewhere else.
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
            // (on its side counts as on its roof: a car that rode one side up a block lies against it at 60 degrees,
            // short of overturned(), and drives nowhere; the core's own word for both is offItsWheels())
            boolean down = s.overturned() || s.offItsWheels();
            if (t % 3600 != 0 || !(down || s.py < restY - 0.75 || s.speed() < 0.5)) {
                return;
            }
            int tiles = 2 * EDGE / 32;
            s.px = -EDGE + 32 * next(tiles) + 14.5 + next(2);
            s.pz = -EDGE + 32 * next(tiles) + 2.5 + next(10);
            s.py = restY + 0.25;
            s.vx = s.vy = s.vz = s.wx = s.wy = s.wz = 0;
            if (down) {
                s.qw = 1;
                s.qx = s.qy = s.qz = 0;
                s.offWheels = 0;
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

    /**
     * A car standing at a place, turned by a quaternion given as plain numbers. Not {@link CarState#spawn} with a yaw:
     * that takes a sine and a cosine, which the design leaves to ONE side (the server creates the car and its state
     * travels as exact bytes). Even a yaw of 0 differs there: the JVM's sine of -0.0 is -0.0, the browser's negation
     * gives +0.0 first (see {@link #ops}), so the two spawned states differ in the sign of a zero.
     */
    static CarState place(CarSpec spec, Vec3 origin, Quat q) {
        CarState s = CarState.spawn(spec, origin, 0, spec.fuelCapacity);
        s.setRotation(q);
        s.setPosition(origin.add(q.rotate(spec.comOffset().add(new Vec3(0, spec.originHeight, 0)))));
        return s;
    }

    private static long[] drive(byte[] specBytes, long seed, int steps, int every, byte[][] end) {
        CarSpec spec = CarSpec.decode(specBytes);
        GridWorld world = course();
        CarSim sim = new CarSim(spec, Surfaces.standard());
        // (yaw 0: a turned spawn takes sines, which only the server computes; the car turns by driving)
        CarState s = place(spec, new Vec3(14.5, 0, 0.5), Quat.IDENTITY);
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

    /** Where the slides are driven: a wide road with a patch of grass, sand and ice, two kerbs and a wall. */
    private static GridWorld pan() {
        return new GridWorld(Surfaces.ROAD).fill(-150, -1, 60, -100, -1, 110, Shapes.FULL, Surfaces.GRASS)
                .fill(100, -1, 60, 150, -1, 110, Shapes.FULL, Surfaces.SAND).fill(-20, -1, 130, 20, -1, 150, Shapes.FULL, Surfaces.ICE)
                .fill(-60, 0, -40, 60, 0, -40, Shapes.BOTTOM_SLAB, Surfaces.STONE).fill(-60, 0, 90, -30, 0, 90, Shapes.CARPET, Surfaces.WOOD)
                .fill(-160, 0, 160, 160, 2, 160, Shapes.FULL, Surfaces.STONE);
    }

    /**
     * Slides, on and on ({@link #drive}'s script seldom holds one): up to speed, a flick with the handbrake, a lift or
     * the key alone, then the key in, let go or against it for a moment at a time, over to the other side now and then,
     * and at last everything let go. out[0] = the spawned state's hash, out[k] = after k × every steps; {@code seen}
     * (or null): steps with the car more than 15 degrees sideways at speed, to each side, and with the handbrake.
     */
    public static long[] slide(byte[] specBytes, long seed, int steps, int every, byte[][] end, int[] seen) {
        CarSpec spec = CarSpec.decode(specBytes);
        GridWorld world = pan();
        CarSim sim = new CarSim(spec, Surfaces.standard());
        CarState s = place(spec, new Vec3(0.5, 0, 0.5), Quat.IDENTITY);
        s.occupied = true;
        Script pick = new Script(seed);
        long[] out = new long[1 + steps / every];
        long h = hash(FNV, s.encode());
        out[0] = h;
        int phase = 0, left = 0, side = 1, more = 0;
        CarInput in = CarInput.NONE;
        for (int t = 1; t <= steps; t++) {
            if (t % 1200 == 0 && (s.px > 140 || s.px < -140 || s.pz > 150 || s.pz < -200 || s.offItsWheels() || s.speed() < 0.5)) {
                CarState fresh = place(spec, new Vec3(0.5, 0, 0.5), Quat.IDENTITY);
                fresh.occupied = true;
                s = fresh;
                phase = 0;
                left = 0;
            }
            if (left-- <= 0) {
                switch (phase) {
                    case 0:                                      // up to speed (5 s at most: W alone can hold a slide for ever)
                        in = new CarInput(255, 0, 0, false);
                        left = s.speed() < 0.6 * spec.topSpeed && more++ < 25 ? 24 : 0;
                        if (left == 0) phase = 1;
                        break;
                    case 1:                                      // in
                        side = pick.next(2) == 0 ? 1 : -1;
                        int how = pick.next(3);
                        in = new CarInput(how == 1 ? 0 : 255, 0, 127 * side, how == 0);
                        left = 24 + pick.next(50);
                        more = 6 + pick.next(14);
                        phase = 2;
                        break;
                    case 2:                                      // held, by keys or a stick, and over to the other side
                        int k = pick.next(8);
                        if (k == 7) side = -side;
                        int steer = k < 3 ? 0 : k < 5 ? 127 * side : k == 5 ? -127 * side : k == 6 ? (pick.next(255) - 127) : 127 * side;
                        in = new CarInput(pick.next(9) == 0 ? pick.next(256) : 255, 0, steer, pick.next(12) == 0);
                        left = k == 5 ? 12 + pick.next(24) : k == 7 ? 90 + pick.next(60) : 20 + pick.next(70);
                        if (--more <= 0) phase = 3;
                        break;
                    default:                                     // out
                        in = pick.next(3) == 0 ? new CarInput(0, 200, 0, false) : CarInput.NONE;
                        left = 120;
                        more = 0;
                        phase = 0;
                        break;
                }
            }
            sim.substep(s, in, world);
            h = hash(h, s.encode());
            if (t % every == 0) {
                out[t / every] = h;
            }
            if (seen != null && s.speed() > 5) {
                double left2 = s.velocity().dot(s.rotation().rotate(Vec3.LEFT));
                if (left2 > 0.26 * s.speed()) seen[0]++;
                if (left2 < -0.26 * s.speed()) seen[1]++;
                if (in.handbrake) seen[2]++;
            }
        }
        if (end != null) {
            end[0] = s.encode();
        }
        return out;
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
                new PhysCar(new CarSim(a, surfaces), world, place(a, new Vec3(0.5, 0, 0.5), Quat.IDENTITY)),
                // the second stands across the way at an angle (about 33 degrees), written as plain numbers
                new PhysCar(new CarSim(b, surfaces), world, place(b, new Vec3(0.9, 0, 12.5), new Quat(0.96, 0, -0.28, 0)))};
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

    // ------------------------------------------------------------------------------------------------ the operations

    private static final double[] AWKWARD = {0.0, -0.0, 1, -1, 0.5, -0.5, 1.5, -1.5, 2.5, -2.5, 0.49999999999999994, -0.49999999999999994,
            Double.MIN_VALUE, -Double.MIN_VALUE, Double.MIN_NORMAL, 1e-310, -1e-310, Double.MAX_VALUE, -Double.MAX_VALUE,
            Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NaN, 4503599627370496.0, 4503599627370497.0, -4503599627370497.0,
            9007199254740992.0, 9007199254740993.0, 2147483647.0, 2147483647.5, 2147483648.0, -2147483648.0, -2147483648.5, -2147483649.0,
            9.223372036854775807e18, -9.223372036854775808e18, 1.8446744073709552e19, 0.1, 0.2, 0.3, 1.0 / 3, 2.0 / 3, 1e300, 1e-300,
            3.141592653589793, 6.283185307179586, 1e16, 123456.789, -0.001, 255.5, 254.5, 32767.5, 0.9999999999999999, 1.0000000000000002,
            16777216.0, 16777217.0, 3.4028234663852886e38, 3.4028235677973366e38, 1.401298464324817e-45, 7.006492321624085e-46};

    /** The numbers every operation is tried on: the awkward ones, then a few thousand from the generator (any bit
     * pattern, and ordinary sizes). */
    private static double[] numbers() {
        double[] v = new double[AWKWARD.length + 6000];
        System.arraycopy(AWKWARD, 0, v, 0, AWKWARD.length);
        long x = 0x9e3779b97f4a7c15L;
        for (int i = AWKWARD.length; i < v.length; i++) {
            x = x * 6364136223846793005L + 1442695040888963407L;
            long bits = x ^ (x >>> 29);
            switch (i % 3) {
                case 0 -> v[i] = Double.longBitsToDouble(bits);                               // anything at all
                case 1 -> v[i] = ((bits >> 11) * 0x1.0p-52) * 100;                              // within +-200
                default -> v[i] = ((bits >> 11) * 0x1.0p-52) * ((bits & 7) == 0 ? 1e9 : 3);     // small, sometimes large
            }
        }
        return v;
    }

    private static long fold(long h, double r) {
        long bits = Double.doubleToLongBits(r);          // (every NaN as one: which NaN an operation makes is not Java's to say)
        for (int i = 0; i < 8; i++) {
            h = (h ^ (bits >>> (i * 8) & 0xff)) * PRIME;
        }
        return h;
    }

    private static long fold(long h, long bits) {
        for (int i = 0; i < 8; i++) {
            h = (h ^ (bits >>> (i * 8) & 0xff)) * PRIME;
        }
        return h;
    }

    /** The operations by name, in the order {@link #ops} answers them. The first group is everything the simulation
     * step, the state bytes and the wire use: each must give the same bits everywhere. The "setup:" ones are only used
     * where a car is created or drawn, on one side, and are here to be told, not to be equal. */
    public static final String[] OPS = {"negate", "add", "subtract", "multiply", "divide", "multiply-add", "sqrt", "abs", "min", "max",
            "floor", "ceil", "signum", "round", "to int", "to long", "to float", "float to double", "int to double", "long to double",
            "less than", "equals", "compare", "is NaN", "is infinite", "float bits", "double bits", "long multiply", "long shift",
            "int divide", "long divide",
            // the core's own rules for what the browser's compiler does differently (physics.M): these must be equal
            "M.neg", "M.neg float", "M.neg int", "M.neg long", "M.round", "M.round float", "M.finite", "M.nan", "M.infinite",
            "setup:toRadians", "setup:StrictMath.sin", "setup:StrictMath.cos", "setup:StrictMath.tan", "setup:Math.sin", "setup:Math.cos",
            "setup:Math.exp", "setup:Math.acos", "setup:Math.atan", "setup:IEEEremainder", "setup:sin(-0.0) sign", "setup:spawn yaw 0"};

    /** One hash per operation of {@link #OPS} over the same numbers (pairs for the two-number ones). */
    public static long[] ops() {
        return ops(-1, null);
    }

    /** The hash of operation {@code op} after each input in turn: where it first differs is the input that differs. */
    public static long[] opTrail(int op) {
        long[] trail = new long[numbers().length];
        ops(op, trail);
        return trail;
    }

    /** The three numbers input {@code i} tries the operations on, as raw bits. */
    public static long[] opInput(int i) {
        double[] abc = new double[3];
        pick(numbers(), i, abc);
        return new long[] {Double.doubleToRawLongBits(abc[0]), Double.doubleToRawLongBits(abc[1]), Double.doubleToRawLongBits(abc[2])};
    }

    private static void pick(double[] v, int i, double[] abc) {
        int n = v.length;
        abc[0] = v[i];
        abc[1] = v[(i * 7 + 3) % n];
        abc[2] = v[(i * 13 + 5) % n];
        if (i < AWKWARD.length * AWKWARD.length && i >= AWKWARD.length) {             // every awkward number against every other
            abc[0] = AWKWARD[i / AWKWARD.length % AWKWARD.length];
            abc[1] = AWKWARD[i % AWKWARD.length];
        }
    }

    private static long[] ops(int trailOf, long[] trail) {
        double[] v = numbers();
        int n = v.length;
        long[] h = new long[OPS.length];
        java.util.Arrays.fill(h, FNV);
        double[] abc = new double[3];
        for (int i = 0; i < n; i++) {
            if (i > 0 && trail != null) {
                trail[i - 1] = h[trailOf];
            }
            pick(v, i, abc);
            double a = abc[0], b = abc[1], c = abc[2];
            int k = 0;
            h[k] = fold(h[k++], -a);
            h[k] = fold(h[k++], a + b);
            h[k] = fold(h[k++], a - b);
            h[k] = fold(h[k++], a * b);
            h[k] = fold(h[k++], a / b);
            h[k] = fold(h[k++], a * b + c);                                   // (a fused multiply-add would round once)
            h[k] = fold(h[k++], Math.sqrt(a));
            h[k] = fold(h[k++], Math.abs(a));
            h[k] = fold(h[k++], Math.min(a, b));
            h[k] = fold(h[k++], Math.max(a, b));
            h[k] = fold(h[k++], Math.floor(a));
            h[k] = fold(h[k++], Math.ceil(a));
            h[k] = fold(h[k++], Math.signum(a));
            h[k] = fold(h[k++], Math.round(a));
            h[k] = fold(h[k++], (long) (int) a);
            h[k] = fold(h[k++], (long) a);
            h[k] = fold(h[k++], (long) Float.floatToIntBits((float) a));
            h[k] = fold(h[k++], (double) (float) a * 3);
            h[k] = fold(h[k++], (double) (int) Double.doubleToRawLongBits(c) * 0.1);
            h[k] = fold(h[k++], (double) Double.doubleToRawLongBits(c) * 0.1);
            h[k] = fold(h[k++], a < b ? 1L : 0L);
            h[k] = fold(h[k++], a == b ? 1L : 0L);
            h[k] = fold(h[k++], (long) Double.compare(a, b));
            h[k] = fold(h[k++], Double.isNaN(a) ? 1L : 0L);
            h[k] = fold(h[k++], Double.isInfinite(a) ? 1L : 0L);
            h[k] = fold(h[k++], (double) Float.intBitsToFloat((int) Double.doubleToRawLongBits(c)));
            h[k] = fold(h[k++], Double.longBitsToDouble(Double.doubleToRawLongBits(a) ^ 1L << (i & 63)));
            long la = Double.doubleToRawLongBits(c), lb = Double.doubleToRawLongBits(b);
            h[k] = fold(h[k++], la * lb);
            h[k] = fold(h[k++], la >> (i & 63) ^ la >>> (i * 5 & 63) ^ la << (i * 3 & 63));
            h[k] = fold(h[k++], (long) ((int) lb == 0 ? 0 : (int) la / (int) lb + (int) la % (int) lb));
            h[k] = fold(h[k++], lb == 0 ? 0 : la / lb + la % lb);
            h[k] = fold(h[k++], M.neg(a));
            h[k] = fold(h[k++], (long) Float.floatToRawIntBits(M.neg((float) a)));
            h[k] = fold(h[k++], (long) M.neg((int) la));
            h[k] = fold(h[k++], M.neg(la));
            h[k] = fold(h[k++], M.round(a));
            h[k] = fold(h[k++], (long) M.round((float) a));
            h[k] = fold(h[k++], M.finite(a) ? 1L : 0L);
            h[k] = fold(h[k++], M.nan(a) ? 1L : 0L);
            h[k] = fold(h[k++], M.infinite(a) ? 1L : 0L);
            boolean tame = !Double.isNaN(a) && Math.abs(a) < 1e6;             // the setup functions on ordinary angles
            double t = tame ? a : 0.25;
            h[k] = fold(h[k++], StrictMath.toRadians(t));
            h[k] = fold(h[k++], StrictMath.sin(t));
            h[k] = fold(h[k++], StrictMath.cos(t));
            h[k] = fold(h[k++], StrictMath.tan(t));
            h[k] = fold(h[k++], Math.sin(t));
            h[k] = fold(h[k++], Math.cos(t));
            h[k] = fold(h[k++], Math.exp(-Math.abs(t) / 1000));
            h[k] = fold(h[k++], Math.acos(Math.abs(t) <= 1 ? t : 1 / t));
            h[k] = fold(h[k++], Math.atan(t));
            h[k] = fold(h[k++], Math.IEEEremainder(t, 6.283185307179586));
        }
        if (trail != null) {
            trail[n - 1] = h[trailOf];
        }
        double zero = v[0];                                                   // (from the table: nothing folded by the compiler)
        h[OPS.length - 2] = fold(FNV, StrictMath.sin(v[1]));                  // the sine of -0.0
        h[OPS.length - 1] = hash(FNV, CarState.spawn(Cars.spec("diplomat"), new Vec3(zero, zero, zero), zero, 1).encode());
        return h;
    }

    /**
     * The raw bits of the cases where a sign of zero, a NaN or a limit could go another way, by name ("name=bits ..."):
     * what {@link #ops} hashes, spelled out, so a difference is read directly. The numbers come from the table (the
     * compiler folds nothing).
     */
    public static String bits() {
        double pz = AWKWARD[0], nz = AWKWARD[1], one = AWKWARD[2], inf = AWKWARD[19], nan = AWKWARD[21], half = AWKWARD[4];
        StringBuilder sb = new StringBuilder();
        Object[] rows = {
                "neg(+0)", -pz, "neg(-0)", -nz, "0-(+0)", 0.0 - pz, "neg(1)", -one, "neg(nan)", -nan,
                "-0+0", nz + pz, "+0+-0", pz + nz, "-0+-0", nz + nz, "+0-+0", pz - pz, "-0-+0", nz - pz, "+0*-1", pz * -one,
                "-0*-0", nz * nz, "1/-0", one / nz, "1/+0", one / pz, "0/0", pz / pz, "inf-inf", inf - inf, "-0/1", nz / one,
                "min(+0,-0)", Math.min(pz, nz), "min(-0,+0)", Math.min(nz, pz), "max(+0,-0)", Math.max(pz, nz),
                "max(-0,+0)", Math.max(nz, pz), "min(nan,1)", Math.min(nan, one), "max(1,nan)", Math.max(one, nan),
                "abs(-0)", Math.abs(nz), "abs(nan)", Math.abs(nan), "sqrt(-0)", Math.sqrt(nz), "sqrt(-1)", Math.sqrt(-one),
                "floor(-0)", Math.floor(nz), "floor(-0.5)", Math.floor(-half), "floor(-1e-310)", Math.floor(AWKWARD[16]),
                "ceil(-0.5)", Math.ceil(-half), "ceil(-0)", Math.ceil(nz), "signum(-0)", Math.signum(nz), "signum(+0)", Math.signum(pz),
                "signum(nan)", Math.signum(nan), "round(-0.5)", (double) Math.round(-half), "round(0.49999999999999994)",
                (double) Math.round(AWKWARD[10]), "round(2.5)", (double) Math.round(AWKWARD[8]), "round(-2.5)", (double) Math.round(AWKWARD[9]),
                "round(nan)", (double) Math.round(nan), "round(inf)", (double) Math.round(inf),
                "int(nan)", (double) (int) nan, "int(inf)", (double) (int) inf, "int(-inf)", (double) (int) -inf,
                "int(2147483648)", (double) (int) AWKWARD[29], "int(-2147483649)", (double) (int) AWKWARD[32], "int(-0.5)", (double) (int) -half,
                "long(nan)", (double) (long) nan, "long(inf)", (double) (long) inf, "long(-inf)", (double) (long) -inf,
                "long(1.8e19)", (double) (long) AWKWARD[35], "float(0.1)", (double) (float) AWKWARD[36], "float(1e300)", (double) (float) AWKWARD[41],
                "float(-0)", (double) (float) nz, "float(16777217)", (double) (float) AWKWARD[54], "float(1e-46 half)", (double) (float) AWKWARD[58],
                "float(nan)", (double) (float) nan, "compare(+0,-0)", (double) Double.compare(pz, nz), "+0==-0", pz == nz ? one : pz,
                "nan==nan", nan == nan ? one : pz, "nan!=nan", nan != nan ? one : pz, "0.1+0.2", AWKWARD[36] + AWKWARD[37],
                // every comparison with a NaN on either side, as a conditional value and as an if (each compiles to
                // another branch shape), and with ordinary numbers for the same shapes
                "lt(nan,1)", nan < one ? one : pz, "lt(1,nan)", one < nan ? one : pz, "le(nan,1)", nan <= one ? one : pz,
                "le(1,nan)", one <= nan ? one : pz, "gt(nan,1)", nan > one ? one : pz, "gt(1,nan)", one > nan ? one : pz,
                "ge(nan,1)", nan >= one ? one : pz, "ge(1,nan)", one >= nan ? one : pz, "lt(nan,nan)", nan < nan ? one : pz,
                "le(nan,nan)", nan <= nan ? one : pz, "lt(if:nan,1)", ifLess(nan, one), "lt(if:1,nan)", ifLess(one, nan),
                "lt(if:not:nan,1)", ifNotLess(nan, one), "le(if:nan,1)", ifLessOrEqual(nan, one), "gt(if:nan,1)", ifGreater(nan, one),
                "ge(if:nan,1)", ifGreaterOrEqual(nan, one), "ge(ifnot:1,nan)", ifNotGreaterOrEqual(one, nan),
                "lt(and:nan,1)", nan < one && one < inf ? one : pz, "lt(or:nan,1)", nan < one || nan > one ? one : pz,
                "lt(0,1)", pz < one ? one : pz, "lt(1,0)", one < pz ? one : pz, "le(-0,+0)", nz <= pz ? one : pz,
                "lt(-0,+0)", nz < pz ? one : pz, "ge(+0,-0)", pz >= nz ? one : pz, "lt(1,inf)", one < inf ? one : pz,
                "lt(if:0,1)", ifLess(pz, one), "lt(ifnot:0,1)", ifNotLess(pz, one), "ge(if:1,0)", ifGreaterOrEqual(one, pz),
                "isInfinite(nan)", Double.isInfinite(nan) ? one : pz, "isInfinite(inf)", Double.isInfinite(inf) ? one : pz,
                "isInfinite(-inf)", Double.isInfinite(-inf) ? one : pz, "isInfinite(1)", Double.isInfinite(one) ? one : pz,
                "isNaN(nan)", Double.isNaN(nan) ? one : pz, "isNaN(inf)", Double.isNaN(inf) ? one : pz,
                "round(-1.5)", (double) Math.round(AWKWARD[7]), "round(-0.49999999999999994)", (double) Math.round(AWKWARD[11]),
                "round(0.5)", (double) Math.round(half), "round(1.5)", (double) Math.round(AWKWARD[6]),
                "round(floor:-0.5)", Math.floor(-half + 0.5), "round(floor:-2.5)", Math.floor(AWKWARD[9] + 0.5),
                "M.neg(+0)", M.neg(pz), "M.neg(-0)", M.neg(nz), "M.neg(1)", M.neg(one), "M.neg(nan)", M.neg(nan), "M.neg(inf)", M.neg(inf),
                "M.neg(float:+0)", (double) M.neg((float) pz), "M.neg(float:-0)", (double) M.neg((float) nz),
                "M.neg(long:min)", (double) M.neg(Long.MIN_VALUE + (long) pz), "M.neg(int:min)", (double) M.neg(Integer.MIN_VALUE + (int) pz),
                "M.round(-0.5)", (double) M.round(-half), "M.round(0.5)", (double) M.round(half), "M.round(-1.5)", (double) M.round(AWKWARD[7]),
                "M.round(1.5)", (double) M.round(AWKWARD[6]), "M.round(2.5)", (double) M.round(AWKWARD[8]), "M.round(-2.5)", (double) M.round(AWKWARD[9]),
                "M.round(0.49999999999999994)", (double) M.round(AWKWARD[10]), "M.round(-0.49999999999999994)", (double) M.round(AWKWARD[11]),
                "M.round(-0)", (double) M.round(nz), "M.round(nan)", (double) M.round(nan), "M.round(inf)", (double) M.round(inf),
                "M.round(-inf)", (double) M.round(-inf), "M.round(1.8e19)", (double) M.round(AWKWARD[35]),
                "M.round(float:-0.5)", (double) M.round((float) -half), "M.round(float:2.5)", (double) M.round((float) AWKWARD[8]),
                "M.round(float:nan)", (double) M.round((float) nan), "M.round(float:inf)", (double) M.round((float) inf),
                "M.round(float:-inf)", (double) M.round((float) -inf),
                "M.finite(nan)", M.finite(nan) ? one : pz, "M.finite(inf)", M.finite(inf) ? one : pz, "M.finite(-inf)", M.finite(-inf) ? one : pz,
                "M.finite(1)", M.finite(one) ? one : pz, "M.finite(-0)", M.finite(nz) ? one : pz,
                "M.nan(nan)", M.nan(nan) ? one : pz, "M.nan(inf)", M.nan(inf) ? one : pz, "M.nan(1)", M.nan(one) ? one : pz,
                "M.infinite(nan)", M.infinite(nan) ? one : pz, "M.infinite(inf)", M.infinite(inf) ? one : pz,
                "M.infinite(-inf)", M.infinite(-inf) ? one : pz, "M.infinite(1)", M.infinite(one) ? one : pz,
                "0.1*3+0.3", AWKWARD[36] * 3 + AWKWARD[38], "setup:sin(-0)", StrictMath.sin(nz), "setup:sin(+0)", StrictMath.sin(pz),
                "setup:toRadians(-0)", StrictMath.toRadians(nz), "setup:cos(0)", StrictMath.cos(pz), "setup:Math.sin(-0)", Math.sin(nz)};
        for (int i = 0; i < rows.length; i += 2) {
            // raw bits, except that every NaN is told as "nan" plus its raw bits apart (which NaN is not Java's to say)
            double v = (Double) rows[i + 1];
            sb.append(i == 0 ? "" : " ").append(rows[i]).append('=').append(Double.isNaN(v) ? "nan" : hex(Double.doubleToRawLongBits(v)));
        }
        return sb.toString();
    }

    private static double ifLess(double a, double b) {
        if (a < b) {
            return 1;
        }
        return 0;
    }

    private static double ifNotLess(double a, double b) {
        if (!(a < b)) {
            return 1;
        }
        return 0;
    }

    private static double ifLessOrEqual(double a, double b) {
        if (a <= b) {
            return 1;
        }
        return 0;
    }

    private static double ifGreater(double a, double b) {
        if (a > b) {
            return 1;
        }
        return 0;
    }

    private static double ifGreaterOrEqual(double a, double b) {
        if (a >= b) {
            return 1;
        }
        return 0;
    }

    private static double ifNotGreaterOrEqual(double a, double b) {
        if (!(a >= b)) {
            return 1;
        }
        return 0;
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
     * seed steps", "slide" and "slidestate" like the drives, "pair spechexA spechexB seed steps every" (the browser hook and the JVM runner both call this). */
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
            case "slide":
                return join(slide(unhex(p[1]), Long.parseLong(p[2]), Integer.parseInt(p[3]), Integer.parseInt(p[4]), null, null));
            case "slidestate": {
                byte[][] end = new byte[1][];
                slide(unhex(p[1]), Long.parseLong(p[2]), Integer.parseInt(p[3]), Integer.parseInt(p[3]), end, null);
                return hex(end[0]);
            }
            case "ops":
                return join(ops());
            case "bits":
                return bits();
            case "library":
                return LibCheck.table(Integer.parseInt(p[1]));
            case "divide":
                return LibCheck.divide(Integer.parseInt(p[1]), Integer.parseInt(p[2]));
            case "race":
                return LibCheck.race(unhex(p[1]));
            case "optrail":
                return join(opTrail(Integer.parseInt(p[1])));
            case "opinput":
                return join(opInput(Integer.parseInt(p[1])));
            case "opnames":
                return String.join("|", OPS);
            case "pair":
                return join(pair(unhex(p[1]), unhex(p[2]), Long.parseLong(p[3]), Integer.parseInt(p[4]), Integer.parseInt(p[5])));
            default:
                return "?";
        }
    }
}
