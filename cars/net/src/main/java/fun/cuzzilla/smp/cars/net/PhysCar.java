package fun.cuzzilla.smp.cars.net;

import fun.cuzzilla.smp.cars.physics.CarModifiers;
import fun.cuzzilla.smp.cars.physics.CarState;
import fun.cuzzilla.smp.cars.physics.World;

/**
 * The adapter: one car of the shared physics core (cars/physics) behind the net layer's {@link CarSim}. The same class
 * runs on the server and in the browser; it adds no arithmetic of its own to the simulation (it only moves the core's
 * exact bytes and calls its step), so the two sides stay bit-identical exactly when the core does.
 *
 * It is pinned to the core's API (substep, CarState.encode/decode, CarModifiers), not to how the car drives.
 */
public final class PhysCar implements CarSim {
    /** {@link CarView#flags} bits. */
    public static final int AIRBORNE = 1, SHIFTING = 2, RUNNING = 4, SKID_FRONT = 8, SKID_REAR = 16, IN_FLUID = 32, IN_LAVA = 64, CLIMB_BLOCKED = 128;
    /** A wheel sliding faster than this (m/s) skids (sound, marks, smoke). */
    public static final double SKID = 2.5;

    private final fun.cuzzilla.smp.cars.physics.CarSim sim;
    private final fun.cuzzilla.smp.cars.physics.CarSpec spec;
    private World world;
    private final CarState s;
    private int lastPacked;
    private fun.cuzzilla.smp.cars.physics.CarInput last = fun.cuzzilla.smp.cars.physics.CarInput.NONE;

    /**
     * @param sim   the core's simulator for this car's spec (one per thread; cars of one spec may share it)
     * @param world the blocks as this side knows them (unloaded = {@link World#UNKNOWN} = solid, on both sides)
     * @param start where the car is (CarState.spawn, or a saved state)
     */
    public PhysCar(fun.cuzzilla.smp.cars.physics.CarSim sim, World world, CarState start) {
        this.sim = sim;
        this.spec = sim.spec();
        this.world = world;
        if (start.wheels != spec.wheelCount()) {
            throw new IllegalArgumentException("wheel count");
        }
        this.s = start.copy();
    }

    /** What the net layer needs of a physics spec: the hull box around the body boxes (about the centre of mass) and the limits. */
    public static CarSpec netSpec(fun.cuzzilla.smp.cars.physics.CarSpec p) {
        CarSpec c = new CarSpec();
        c.boxes = contactBoxes(p);
        double x0 = Double.POSITIVE_INFINITY, y0 = x0, z0 = x0, x1 = Double.NEGATIVE_INFINITY, y1 = x1, z1 = x1;
        for (int b = 0; b + 5 < c.boxes.length; b += 6) {
            x0 = Math.min(x0, c.boxes[b]);
            y0 = Math.min(y0, c.boxes[b + 1]);
            z0 = Math.min(z0, c.boxes[b + 2]);
            x1 = Math.max(x1, c.boxes[b + 3]);
            y1 = Math.max(y1, c.boxes[b + 4]);
            z1 = Math.max(z1, c.boxes[b + 5]);
        }
        c.mass = p.mass;
        c.hx = (x1 - x0) / 2;
        c.hy = (y1 - y0) / 2;
        c.hz = (z1 - z0) / 2;
        c.cx = (x1 + x0) / 2;
        c.cy = (y1 + y0) / 2;
        c.cz = (z1 + z0) / 2;
        c.maxSpeed = p.maxSpeed();
        c.maxAccel = p.maxAccel();
        c.maxAngVel = p.maxAngular();
        c.restitution = p.restitution;
        c.friction = p.contactFriction;
        return c;
    }

    /**
     * The car's body as it is modelled: {@link #netSpec} with the box around every body box (hx, hy, hz about cx, cy,
     * cz) and the body boxes themselves, instead of the contact shapes. For a host's own geometry: where a player
     * clicks, where one gets out, how much room a car needs. (netSpec's bounds are around the contact shapes, whose
     * hull reaches down to the hubs: lower and taller than the body.)
     */
    public static CarSpec bodySpec(fun.cuzzilla.smp.cars.physics.CarSpec p) {
        CarSpec c = netSpec(p);
        double x0 = Double.POSITIVE_INFINITY, y0 = x0, z0 = x0, x1 = Double.NEGATIVE_INFINITY, y1 = x1, z1 = x1;
        for (int b = 0; b + 5 < p.body.length; b += 6) {
            x0 = Math.min(x0, p.body[b]);
            y0 = Math.min(y0, p.body[b + 1]);
            z0 = Math.min(z0, p.body[b + 2]);
            x1 = Math.max(x1, p.body[b + 3]);
            y1 = Math.max(y1, p.body[b + 4]);
            z1 = Math.max(z1, p.body[b + 5]);
        }
        c.hx = (x1 - x0) / 2;
        c.hy = (y1 - y0) / 2;
        c.hz = (z1 - z0) / 2;
        c.cx = (x1 + x0) / 2;
        c.cy = (y1 + y0) / 2;
        c.cz = (z1 + z0) / 2;
        c.boxes = p.body.clone();
        return c;
    }

    /**
     * What one car meets another with, as boxes about the centre of mass (min xyz, max xyz each): the shapes the core's
     * car-against-car contact is made of (physics {@code CarPair}, written again here because that one is private to
     * the core): the hull (every body box below the roof, as one box, the body's whole length and down to the hubs at
     * the static ride height) and the cabin (the boxes that reach the roof, as one box). The net layer's own box test
     * ({@link Collide#overlap}: a touch judged before two cars are one simulation, how near two cars are) has to see
     * the cars the core will collide. With the raw body boxes it did not: a body drawn as steps (the quad's nose is a
     * lip 5 cm thick, 26 cm ahead of the next box under it) let two cars that pitch slip past each other's lips, a
     * quarter of a block each.
     *
     * <p>The core's third shape, a cylinder per tyre, is not here. The core lets it count only under the hubs and
     * where a tyre stands proud of its body; no launch car's tyres reach past its hull's ends, and to the side only
     * the quad's do (3 cm) and the built-in sedan's (5 cm).
     */
    static double[] contactBoxes(fun.cuzzilla.smp.cars.physics.CarSpec s) {
        double[] out = new double[12];
        int n = 0;
        double roof = Double.NEGATIVE_INFINITY;
        for (int i = 0; i + 5 < s.body.length; i += 6) {
            roof = Math.max(roof, s.body[i + 4]);
        }
        for (int g = 0; g < 2; g++) {
            double x0 = 1e9, y0 = 1e9, z0 = 1e9, x1 = -1e9, y1 = -1e9, z1 = -1e9;
            for (int i = 0; i + 5 < s.body.length; i += 6) {
                boolean cabin = s.body[i + 4] >= roof - 1e-9;
                if (cabin != (g == 1)) {
                    continue;
                }
                x0 = Math.min(x0, s.body[i]);
                y0 = Math.min(y0, s.body[i + 1]);
                z0 = Math.min(z0, s.body[i + 2]);
                x1 = Math.max(x1, s.body[i + 3]);
                y1 = Math.max(y1, s.body[i + 4]);
                z1 = Math.max(z1, s.body[i + 5]);
            }
            if (g == 0) {
                for (fun.cuzzilla.smp.cars.physics.CarSpec.Wheel w : s.wheels) {
                    y0 = Math.min(y0, w.y - w.restLength + s.mass * s.gravity / s.wheels.length / w.spring);
                }
                for (int i = 0; i + 5 < s.body.length; i += 6) {
                    z0 = Math.min(z0, s.body[i + 2]);
                    z1 = Math.max(z1, s.body[i + 5]);
                }
            }
            if (x0 > x1) {
                continue;                                // (a one-box body has no separate hull)
            }
            out[n++] = x0;
            out[n++] = y0;
            out[n++] = z0;
            out[n++] = x1;
            out[n++] = y1;
            out[n++] = z1;
        }
        return java.util.Arrays.copyOf(out, n);
    }

    public fun.cuzzilla.smp.cars.physics.CarSpec spec() {
        return spec;
    }

    /** The core's state, for reading (HUD: fuel, wear, impact; sounds: slip and surface per wheel). Never write to it. */
    public CarState state() {
        return s;
    }

    public void world(World w) {
        world = w;
    }

    @Override
    public void step(int input) {
        int sim4 = input & ~(CarInput.HORN | CarInput.LIGHTS | CarInput.DOORS);
        if (sim4 != lastPacked) {
            lastPacked = sim4;
            last = fun.cuzzilla.smp.cars.physics.CarInput.unpack(sim4);
        }
        sim.substep(s, last, world, push);
        if (s.impact > hit) {
            hit = s.impact;
            hitNx = s.impactNx;
            hitNy = s.impactNy;
            hitNz = s.impactNz;
        }
    }

    private fun.cuzzilla.smp.cars.physics.Vec3 push = fun.cuzzilla.smp.cars.physics.Vec3.ZERO;

    /** A force on the car (N, world axes) in every step from now on; zero = none. Server only, on a car nobody drives. */
    public void push(double x, double y, double z) {
        push = x == 0 && y == 0 && z == 0 ? fun.cuzzilla.smp.cars.physics.Vec3.ZERO : new fun.cuzzilla.smp.cars.physics.Vec3(x, y, z);
    }

    private double hit, hitNx, hitNy, hitNz;

    /**
     * The hardest hit against blocks since the last call: closing speed in m/s (0 = none) and, in {@code normal}, the
     * direction the blocks pushed back. For the server's damage rules and the client's crash sound.
     */
    @Override
    public double takeImpact(double[] normal) {
        double h = hit;
        normal[0] = hitNx;
        normal[1] = hitNy;
        normal[2] = hitNz;
        hit = 0;
        return h;
    }

    @Override
    public void view(CarView o) {
        o.px = s.px;
        o.py = s.py;
        o.pz = s.pz;
        o.qx = s.qx;
        o.qy = s.qy;
        o.qz = s.qz;
        o.qw = s.qw;
        o.vx = s.vx;
        o.vy = s.vy;
        o.vz = s.vz;
        o.wx = s.wx;
        o.wy = s.wy;
        o.wz = s.wz;
        o.steer = s.steer;
        o.wheels = s.wheels;
        boolean front = false, rear = false;
        for (int i = 0; i < s.wheels; i++) {
            o.compression[i] = s.compression[i];
            o.spin[i] = s.spin[i];
            if (s.grounded[i] && s.slip[i] > SKID) {
                if (spec.wheels[i].z > 0) {
                    front = true;
                } else {
                    rear = true;
                }
            }
        }
        o.rpm = s.running ? s.rpm() : 0;
        o.gear = s.gear;
        o.flags = (s.airborne ? AIRBORNE : 0) | (s.shifting ? SHIFTING : 0) | (s.running ? RUNNING : 0) | (front ? SKID_FRONT : 0)
                | (rear ? SKID_REAR : 0) | (s.fluidDepth > 0 ? IN_FLUID : 0) | (s.inLava ? IN_LAVA : 0) | (s.climbBlocked ? CLIMB_BLOCKED : 0);
    }

    @Override
    public byte[] save() {
        return s.encode();
    }

    private CarState decode(byte[] exact) {
        CarState d = CarState.decode(exact, spec);           // throws IllegalArgumentException on anything a car of this
                                                             // spec cannot be (the core's own sane()); our checks follow
        if (d.wheels != s.wheels) {
            throw new IllegalArgumentException("wheel count");
        }
        double sum = d.px + d.py + d.pz + d.qw + d.qx + d.qy + d.qz + d.vx + d.vy + d.vz + d.wx + d.wy + d.wz + d.steer + d.engineSpeed
                + d.shiftTimer + d.reverseTimer + d.fuel + d.crankTimer + d.powerScale + d.topSpeedScale + d.sleepTimer
                + d.askTimer + d.cutTimer + d.holdTimer + d.launchTimer + d.against;
        for (int i = 0; i < d.wheels; i++) {
            sum += d.spin[i] + d.compression[i] + d.wear[i];
        }
        if (!M.finite(sum)) {
            throw new IllegalArgumentException("not a number");
        }
        double q = d.qw * d.qw + d.qx * d.qx + d.qy * d.qy + d.qz * d.qz;
        if (q < 0.98 || q > 1.02 || d.gear == 0 || d.gear < -1 || d.gear > spec.forwardGears()) {
            throw new IllegalArgumentException("not a state of this car");
        }
        // Every number within what a car can be. The bytes may come from a modified client, and a simulation fed a
        // wheel at 1e300 rad/s (finite!) must never get the chance to spin forever or blow up: refuse it here.
        boolean ok = in(d.px, 4e7) && in(d.py, 1e5) && in(d.pz, 4e7) && in(d.vx, 500) && in(d.vy, 500) && in(d.vz, 500)
                && in(d.wx, 200) && in(d.wy, 200) && in(d.wz, 200) && in(d.steer, 10) && d.engineSpeed >= 0 && d.engineSpeed <= 5000
                && d.shiftTimer >= 0 && d.shiftTimer <= 60 && in(d.reverseTimer, 60) && d.crankTimer >= 0 && d.crankTimer <= 60
                && d.sleepTimer >= 0 && d.sleepTimer <= 3600 && d.fuel >= 0 && d.fuel <= 1e6 && d.powerScale >= 0 && d.powerScale <= 10
                && d.topSpeedScale >= 0 && d.topSpeedScale <= 10 && d.steps >= 0;
        for (int i = 0; ok && i < d.wheels; i++) {
            ok = in(d.spin[i], 5000) && in(d.compression[i], 4) && d.wear[i] >= 0 && d.wear[i] <= 1;
        }
        if (!ok) {
            throw new IllegalArgumentException("out of range");
        }
        return d;
    }

    private static boolean in(double v, double most) {
        return v >= M.neg(most) && v <= most;
    }

    @Override
    public void load(byte[] exact) {
        s.copyFrom(decode(exact));
    }

    @Override
    public void loadMotion(byte[] claimed) {
        CarState d = decode(claimed);
        CarModifiers mine = CarModifiers.of(s);
        long steps = s.steps;
        boolean occupied = s.occupied;
        boolean asleep = s.asleep;
        double sleepTimer = s.sleepTimer, rockTimer = s.rockTimer;
        double[] rock = s.rock.clone();
        s.copyFrom(d);
        mine.applyTo(s);                                     // fuel, wear, flats, scales, engine enabled: the server's
        s.steps = steps;                                     // the clock is the server's too
        s.occupied = occupied;                               // ... and whether someone sits at the wheel
        s.asleep = asleep;
        s.sleepTimer = sleepTimer;
        s.rockTimer = rockTimer;
        System.arraycopy(rock, 0, s.rock, 0, rock.length);
        if (s.running && (!s.engineEnabled || s.fuel <= 0)) {
            s.running = false;
        }
    }

    @Override
    public void motion(CarView c) {
        s.px = c.px;
        s.py = c.py;
        s.pz = c.pz;
        s.qx = c.qx;
        s.qy = c.qy;
        s.qz = c.qz;
        s.qw = c.qw;
        s.vx = c.vx;
        s.vy = c.vy;
        s.vz = c.vz;
        s.wx = c.wx;
        s.wy = c.wy;
        s.wz = c.wz;
        s.wake();
    }

    @Override
    public boolean settling() {
        return s.offWheels > 0 && !s.offItsWheels();
    }

    /** How deep the body reaches into the world's blocks now (blocks, 0 = clear). */
    public double terrainDepth() {
        return sim.terrainDepth(s, world);
    }

    /** The last step's terrain contacts again at the present velocity (Push: car-car and car-wall solved together). */
    public void resolveTerrain() {
        sim.resolveTerrain(s);
    }

    @Override
    public void engine(boolean on) {
        s.occupied = on;                                     // (a driver at the wheel: it rolls when pushed; empty: parked)
        s.running = on && s.engineEnabled && s.fuel > 0;
        if (on) {
            s.wake();
        }
    }

    @Override
    public void mods(byte[] blob) {
        readMods(blob, s).applyTo(s);
    }

    /**
     * An S_MODS blob: a field mask (u8: 1 = sets the fuel; u16: bit i = sets wheel i's wear), then the core's record.
     * What the mask leaves out stays as the car has it: a driver burns fuel and rubber while a change of something else
     * (the governor, damage) is on its way, and that must not be handed back. Every number is real either way.
     */
    public static byte[] modsBlob(CarModifiers m, boolean fuel, int wearMask) {
        byte[] core = m.encode(), b = new byte[3 + core.length];
        b[0] = (byte) (fuel ? 1 : 0);
        b[1] = (byte) (wearMask >>> 8);
        b[2] = (byte) wearMask;
        System.arraycopy(core, 0, b, 3, core.length);
        return b;
    }

    /** The record to apply to {@code now}: throws IllegalArgumentException on anything malformed or not finite. */
    static CarModifiers readMods(byte[] blob, CarState now) {
        if (blob.length < 3 || (blob[0] & ~1) != 0) {
            throw new IllegalArgumentException("not car modifiers");
        }
        int wearMask = (blob[1] & 0xff) << 8 | blob[2] & 0xff;
        CarModifiers m = CarModifiers.decode(java.util.Arrays.copyOfRange(blob, 3, blob.length));
        if (m.wear.length != now.wheels || wearMask >>> now.wheels != 0) {
            throw new IllegalArgumentException("wheel count");
        }
        double sum = m.powerScale + m.topSpeedScale + m.fuel;
        for (double w : m.wear) {
            sum += w;
        }
        if (!M.finite(sum)) {
            throw new IllegalArgumentException("not a number");
        }
        if ((blob[0] & 1) == 0) {
            m.fuel = now.fuel;
        }
        for (int i = 0; i < now.wheels; i++) {
            if ((wearMask >>> i & 1) == 0) {
                m.wear[i] = now.wear[i];
            }
        }
        return m;
    }
}
