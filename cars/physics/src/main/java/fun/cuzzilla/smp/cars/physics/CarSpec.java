package fun.cuzzilla.smp.cars.physics;

/**
 * Everything that makes one car model drive the way it does. Units: blocks = metres, kg, seconds, N, N·m, rad.
 * Car-local frame (Minecraft's handedness): z = forward, y = up, x = LEFT; origin = centre of mass. Built once (from the car config / pack) and
 * then treated as immutable: server and client must hold identical specs. {@link #sedan()} is the tuning baseline
 * (docs/CARS-PLAN.md § Tuning).
 */
public final class CarSpec {
    public static final int FL = 0, FR = 1, RL = 2, RR = 3;

    // --- body
    public double mass = 1200;
    /**
     * Gravity (blocks/s²). Real g is 9.81 but Minecraft drops players at ~32 blocks/s², so a car at 9.81 looks floaty
     * next to them; 16 is the feel compromise (tune on the test server).
     */
    public double gravity = 16;
    /**
     * Body collision box in the car frame (bumper to bumper, belly to roof). The belly sits 0.37 above the road at rest:
     * a breakover angle of ~32° clears the crest of a climbed block step (climbReach ramps at ~24°). The drawn model can
     * hang lower; this is only what touches the world.
     */
    public Vec3 bodyMin = new Vec3(-0.9, -0.15, -2.1), bodyMax = new Vec3(0.9, 0.85, 2.1);
    /** Principal moments of inertia about the car's x (pitch), y (yaw), z (roll) axes. */
    public Vec3 inertia;
    /** Angular velocity safety bound (rad/s) and a small angular damping (N·m per rad/s). */
    public double maxAngularSpeed = 25, angularDamping = 150;

    // --- suspension (one corner)
    /** Top of the suspension travel per wheel, car frame (left = +x): FL, FR, RL, RR. */
    public Vec3[] mounts = {new Vec3(0.85, 0.1, 1.3), new Vec3(-0.85, 0.1, 1.3), new Vec3(0.85, 0.1, -1.3),
            new Vec3(-0.85, 0.1, -1.3)};
    /** Mount to wheel centre at full extension. */
    public double restLength = 0.45;
    public double springRate = 26600, damperRate = 2000;
    /** Compression where the bump stop starts, and its stiffness. */
    public double maxCompression = 0.42, bumpStopRate = 250000;
    /** Anti-roll bars (N per m of left/right compression difference), front and rear axle. */
    public double antiRollFront = 12000, antiRollRear = 8000;
    /**
     * Height (along the ground normal) where the tyres' horizontal forces act on the body: the suspension's roll centre.
     * Applying them at the road (0) overstates body roll and jacking compared with a real car's linkage.
     */
    public double rollCenterHeight = 0.1;

    // --- wheels + tyres
    public double wheelRadius = 0.35, wheelInertia = 1.2;
    /** Peak friction coefficient on a grip-1 surface with new tyres. */
    public double mu = 1.15;
    /** Slip ratio and tan(slip angle) at the friction peak; the force falls to slideRatio × peak when sliding. */
    public double kappaPeak = 0.12, alphaPeak = 0.15, slideRatio = 0.72;
    /**
     * Below this speed slips are measured against it (no division blow-up, no jitter), and the tyre hands over to a
     * static-friction hold, so a car parked on a slope or a bank stays exactly where it is (up to μN).
     */
    public double lowSpeed = 2.0;
    /** tan(max steering angle) at a standstill; halves at steerSpeedRef m/s; steering speed in tan units per second. */
    public double maxSteerTan = 0.62, steerSpeedRef = 12, steerRate = 2.2;

    // --- engine + gearbox
    public double[] torqueRpm = {1000, 2500, 4500, 6000, 6800};
    public double[] torqueNm = {220, 280, 300, 270, 220};
    public double idleRpm = 900, redlineRpm = 6800, engineBrakeNm = 60;
    /** Six speeds with a short first gear: Minecraft hills are 1-block steps every few blocks (see climbReach). */
    public double[] gears = {4.4, 2.6, 1.75, 1.3, 1.0, 0.82};
    public double reverseRatio = 3.2, finalDrive = 3.9, efficiency = 0.85;
    public double shiftUpRpm = 6000, shiftDownRpm = 2400, shiftTime = 0.25;
    /** Share of drive torque to the front axle (0 = rear-wheel drive, 0.5 = even 4x4). */
    public double frontDrive = 0;
    /** Limited-slip coupling between an axle's wheels (N·m per rad/s of spin difference). */
    public double lsd = 40;

    // --- brakes
    public double brakeFrontNm = 2600, brakeRearNm = 1700, handbrakeNm = 4000;
    public boolean abs = true;

    // --- speed (owner 2026-12-21: top speed near elytra cruise; roads make cars faster)
    /**
     * Governor speed on a road (blocks/s). 28 ≈ 100 km/h: just under rocket-boosted elytra cruise (~30-34 blocks/s),
     * so a car never outruns chunk generation faster than an elytra already does. Off-road surfaces allow a fraction
     * ({@link Surfaces.Surface#topSpeedFactor}).
     */
    public double topSpeed = 28, reverseTopSpeed = 8, governorBand = 2;
    /** Aerodynamic drag (N per (m/s)²) and the extra drag beyond 108 % of the allowed speed (N per m/s), for downhills. */
    public double drag = 0.42, overspeedDrag = 600;

    // --- fuel + wear (owner 2026-12-21: simple fuel; tyre wear + repairs)
    public double fuelCapacity = 40;
    /** Fuel per second while the engine runs, and per kJ of engine work. */
    public double fuelIdle = 0.0008, fuelPerKj = 0.0004;
    /** Tyre wear per metre rolled under nominal load, and per metre of sliding; grip lost when fully worn. */
    public double wearPerMeter = 0.000004, wearPerSlipMeter = 0.0004, wearGripLoss = 0.45;

    // --- collisions
    public double restitution = 0.15, contactFriction = 0.4;
    /** Body hits whose push-up is at most this are resolved upward (a kerb, a slab), like Minecraft's step height. */
    public double stepUp = 0.6;
    /**
     * A wheel looks this far ahead/behind for a step to climb, up to climbMax high (1 block), and ramps onto it over that
     * distance (~27°): Minecraft terrain is made of 1-block steps a real car couldn't take, so every car can, smoothly,
     * before its bumper reaches the step.
     */
    public double climbReach = 2.4, climbMax = 1.05;
    /** The body's lowest points at the bumpers sit this much higher than its belly (approach/departure angle ~30°). */
    public double bumperLift = 0.25;

    /** The tuning baseline: a 1.2 t rear-wheel-drive sedan. */
    public static CarSpec sedan() {
        CarSpec s = new CarSpec();
        s.inertia = boxInertia(s.mass, s.bodyMin, s.bodyMax, 0.8);
        return s;
    }

    /** Box inertia (m/12 (b² + c²) per axis), scaled for mass concentrated toward the middle. */
    public static Vec3 boxInertia(double mass, Vec3 min, Vec3 max, double factor) {
        double w = max.x - min.x, h = max.y - min.y, l = max.z - min.z;
        double k = mass / 12 * factor;
        return new Vec3(k * (h * h + l * l), k * (w * w + l * l), k * (w * w + h * h));
    }

    public boolean front(int wheel) { return wheel < 2; }

    public int forwardGears() { return gears.length; }

    /** Engine torque at an rpm (piecewise linear, flat beyond the table's ends). */
    public double torqueAt(double rpm) {
        double[] r = torqueRpm, t = torqueNm;
        if (rpm <= r[0]) return t[0];
        for (int i = 1; i < r.length; i++) {
            if (rpm <= r[i]) return t[i - 1] + (t[i] - t[i - 1]) * (rpm - r[i - 1]) / (r[i] - r[i - 1]);
        }
        return t[t.length - 1];
    }

    /** Rejects a spec that would make the simulation misbehave. */
    public void validate() {
        if (inertia == null) throw new IllegalStateException("inertia not set (use boxInertia)");
        if (mounts.length != 4) throw new IllegalStateException("four wheels");
        if (torqueRpm.length != torqueNm.length || torqueRpm.length < 2) throw new IllegalStateException("torque table");
        if (gears.length < 1) throw new IllegalStateException("gears");
        if (mass <= 0 || wheelRadius <= 0 || springRate <= 0 || topSpeed <= 0) throw new IllegalStateException("bad numbers");
    }
}
