package fun.cuzzilla.smp.cars.physics;

/**
 * One car's full simulation state, sized for its spec's wheel count. {@link #encode()} is exact (every double's bits),
 * so a server correction puts the driver's client back on precisely the server's state and both continue
 * identically. {@link #snapshot()} is the compact form for other players, who only interpolate.
 *
 * <p>Server-owned fields ({@link #fuel}, {@link #wear}, {@link #engineEnabled}, {@link #powerScale},
 * {@link #topSpeedScale}, {@link #flatMask}) are never taken from a driver's claim: the server writes them (refuel,
 * repair, tyre swap, damage) and the client adopts them from the next authoritative state, at a tick boundary.
 */
public final class CarState {
    public final int wheels;

    // rigid body (world frame, position = centre of mass)
    public double px, py, pz;
    public double qw = 1, qx, qy, qz;
    public double vx, vy, vz;
    public double wx, wy, wz;
    // wheels
    public final double[] spin;        // rad/s
    public final double[] compression; // m (0 = fully extended / airborne)
    public final double[] wear;        // 0 new .. 1 worn out (flat)
    // drivetrain
    public double steer;      // current tan(steering angle), right positive
    public double engineSpeed;// rad/s of the crank
    public int gear = 1;      // 1..n forward, -1 reverse
    public double shiftTimer, reverseTimer;
    public double fuel;
    /** Engine running (false after a stall in deep water / running dry), and seconds of cranking so far. */
    public boolean running = true;
    public double crankTimer;
    /** The automatic clutch is locked (engine and driven wheels turn together) rather than slipping. */
    public boolean clutchLocked;
    /**
     * Someone sits at the wheel (server-owned: set it when they get in or out). An empty car is parked: brake on, it
     * takes a push up to its tyres' grip. With a driver who touches nothing it rolls freely when pushed.
     */
    public boolean occupied;
    // server-owned modifiers
    public boolean engineEnabled = true;
    public double powerScale = 1, topSpeedScale = 1;
    public int flatMask;
    // bookkeeping
    public boolean asleep;
    public double sleepTimer;
    /** Seconds it has rested without a wheel carrying ground load on each side (on its side, roof, belly; any angle). */
    public double offWheels;
    /**
     * What the roll-stability cap has learnt of this car's understeer in the turn it is making (0 = none: it trusts
     * the lock's kinematic lateral, v² tan / L; up to 0.6: the car pulls only 0.4 of that), learnt over about 1.5 s
     * of an established turn and forgotten on a reversal, so a quick flick is capped on the kinematic estimate (CarSim's
     * steering).
     */
    public double rollLearn;
    /**
     * Its parking brake is on: set when an empty car comes to rest, cleared only when someone drives it (it does not
     * let go at speed: a parked car shoved hard slides on its locked wheels and stops, it never starts rolling).
     */
    public boolean parked;
    /**
     * Idle creep is armed: the driver pressed the drive pedal (W, or S in reverse) and hasn't touched the brake pedal
     * since. Armed, an automatic creeps at walking pace with no pedal; a stop with the brake stays a stop (on a keyboard
     * the car doesn't creep on into the wall it was stopped short of, nor back once holding S has found reverse).
     */
    public boolean creep;
    /** Steps (1/120 s) simulated since spawn: the car's clock (the net layer's sequence numbers count these). */
    public long steps;

    // --- outputs (not encoded: recomputed every substep; for sounds, marks, animations, damage)
    /** The hardest contact of the current tick: closing speed (m/s), its push direction and point (world). */
    public transient double impact, impactNx, impactNy, impactNz, impactPx, impactPy, impactPz;
    /** The car's velocity at the impact point at the moment of contact (for ramming). */
    public transient double impactVx, impactVy, impactVz;
    /** The hardest jolt of the tick from mounting a step with the body (m/s lost to it): wear, not a crash. */
    public transient double jolt;
    /** Per wheel: on the ground, sliding speed (m/s), surface id, tan of its steering angle, spin angle (rad, 0..2π). */
    public final transient boolean[] grounded;
    public final transient double[] slip, steerTan, spinAngle;
    public final transient int[] surface;
    /** Pedals as applied (after reverse swap / governor), the clutch's slip (0 locked .. 1 open), in a shift. */
    public transient double appliedThrottle, appliedBrake, clutchSlip;
    public transient boolean shifting, airborne;
    /**
     * Full throttle in a forward gear, engine running, slower than 1 block/s (stalled or sliding back), and either pitched up more than 14° or pressed
     * against a step or high-centred on one: "this slope or step is too much for this car". Not against a wall: anything
     * solid 1.5 blocks above the car's ground just ahead of its nose (a block and a slab, more than any car climbs). Instantaneous; the caller debounces it (e.g.
     * held 2 s) before showing the one-time hint "use a slab road, or an off-roader".
     */
    public transient boolean climbBlocked;
    /** The roll-stability cap held the steering back this step (a car that would roll before its tyres slide). */
    public transient boolean rollCapped;
    /** Fluid: kind (World.FLUID_*) and depth above the car's lowest point; lava touches (the server damages). */
    public transient int fluidKind;
    public transient double fluidDepth;
    public transient boolean inLava;

    public CarState(int wheels) {
        this.wheels = wheels;
        spin = new double[wheels];
        compression = new double[wheels];
        wear = new double[wheels];
        grounded = new boolean[wheels];
        slip = new double[wheels];
        steerTan = new double[wheels];
        spinAngle = new double[wheels];
        surface = new int[wheels];
    }

    public Vec3 position() { return new Vec3(px, py, pz); }

    public Quat rotation() { return new Quat(qw, qx, qy, qz); }

    public Vec3 velocity() { return new Vec3(vx, vy, vz); }

    public Vec3 angularVelocity() { return new Vec3(wx, wy, wz); }

    public double speed() { return Math.sqrt(vx * vx + vy * vy + vz * vz); }

    /** Engine speed in rpm (sound, gauges). */
    /**
     * On its side or roof (its up axis within about 17° of the ground or below it): what the server's "right the car"
     * action looks for, together with the car being still.
     */
    public boolean overturned() { return rotation().rotate(Vec3.UP).y < 0.3; }

    /**
     * Not on its wheels and still: it has rested a second or more without a wheel carrying ground load on each side,
     * at any angle (on its roof; on its side; jammed on its side in a gap at 70°, its lower wheels on the floor, where
     * {@link #overturned} is false; high-centred on a block, its wheels in the air). Asleep it keeps the answer it fell
     * asleep with. The righting rule: the server rights or recovers a car when this holds, whoever is in it.
     */
    public boolean offItsWheels() { return offWheels >= 1; }

    public double rpm() { return engineSpeed * 60 / 6.283185307179586; }

    /** The car's velocity at a world point (ramming, push-back). */
    public Vec3 pointVelocity(Vec3 p) { return velocity().add(angularVelocity().cross(p.sub(position()))); }

    public void setPosition(Vec3 p) { px = p.x; py = p.y; pz = p.z; }

    public void setRotation(Quat q) { qw = q.w; qx = q.x; qy = q.y; qz = q.z; }

    public void setVelocity(Vec3 v) { vx = v.x; vy = v.y; vz = v.z; }

    public void setAngularVelocity(Vec3 w) { wx = w.x; wy = w.y; wz = w.z; }

    /** At a tick boundary (a whole number of game ticks simulated). */
    public boolean atTick() { return steps % CarSim.SUBSTEPS == 0; }

    /** Wakes a sleeping car (a block changed near it, a player pushes it, someone gets in). */
    public void wake() { asleep = false; sleepTimer = 0; }

    /**
     * A parked car standing on a world point (the ground right below its model origin), facing a yaw (Minecraft
     * degrees), with fuel. The centre of mass lands at origin + (comOffset + originHeight up) rotated.
     */
    public static CarState spawn(CarSpec spec, Vec3 origin, double yawDegrees, double fuel) {
        CarState s = new CarState(spec.wheelCount());
        Quat q = Quat.fromYawDegrees(yawDegrees);
        s.setPosition(origin.add(q.rotate(spec.comOffset().add(new Vec3(0, spec.originHeight, 0)))));
        s.setRotation(q);
        s.fuel = fuel;
        s.engineSpeed = spec.idleRpm * 6.283185307179586 / 60;
        for (int i = 0; i < s.wheels; i++)                          // resting on its springs (no damper kick)
            s.compression[i] = spec.mass * spec.gravity / s.wheels / spec.wheels[i].spring;
        return s;
    }

    public CarState copy() {
        CarState c = new CarState(wheels);
        c.copyFrom(this);
        return c;
    }

    public void copyFrom(CarState o) {
        if (o.wheels != wheels) throw new IllegalArgumentException("wheel count");
        byte[] b = o.encode();
        decodeInto(b, this);
        impact = o.impact; impactNx = o.impactNx; impactNy = o.impactNy; impactNz = o.impactNz;
        impactPx = o.impactPx; impactPy = o.impactPy; impactPz = o.impactPz;
        impactVx = o.impactVx; impactVy = o.impactVy; impactVz = o.impactVz; jolt = o.jolt;
        System.arraycopy(o.grounded, 0, grounded, 0, wheels);
        System.arraycopy(o.slip, 0, slip, 0, wheels);
        System.arraycopy(o.steerTan, 0, steerTan, 0, wheels);
        System.arraycopy(o.spinAngle, 0, spinAngle, 0, wheels);
        System.arraycopy(o.surface, 0, surface, 0, wheels);
        appliedThrottle = o.appliedThrottle; appliedBrake = o.appliedBrake; clutchSlip = o.clutchSlip;
        shifting = o.shifting; airborne = o.airborne; climbBlocked = o.climbBlocked; rollCapped = o.rollCapped;
        fluidKind = o.fluidKind; fluidDepth = o.fluidDepth; inLava = o.inLava;
    }

    // ------------------------------------------------------------------ exact encoding
    private static final int FORMAT = 2;

    public static int exactBytes(int wheels) { return 1 + 1 + (13 + 3 * wheels + 11) * 8 + 4 + 4 + 1 + 8; }

    /** Exact state (every bit), for corrections and for saving a car. */
    public byte[] encode() {
        byte[] b = new byte[exactBytes(wheels)];
        int[] at = {0};
        b[at[0]++] = FORMAT;
        b[at[0]++] = (byte) wheels;
        double[] d = {px, py, pz, qw, qx, qy, qz, vx, vy, vz, wx, wy, wz};
        for (double v : d) putD(b, at, v);
        for (int w = 0; w < wheels; w++) putD(b, at, spin[w]);
        for (int w = 0; w < wheels; w++) putD(b, at, compression[w]);
        for (int w = 0; w < wheels; w++) putD(b, at, wear[w]);
        double[] e = {steer, engineSpeed, shiftTimer, reverseTimer, fuel, crankTimer, powerScale, topSpeedScale,
                sleepTimer, offWheels, rollLearn};
        for (double v : e) putD(b, at, v);
        putInt(b, at, gear);
        putInt(b, at, flatMask);
        b[at[0]++] = (byte) ((running ? 1 : 0) | (engineEnabled ? 2 : 0) | (asleep ? 4 : 0) | (clutchLocked ? 8 : 0)
                | (occupied ? 16 : 0) | (parked ? 32 : 0) | (creep ? 64 : 0));
        putLong(b, at, steps);
        return b;
    }

    public static CarState decode(byte[] b, CarSpec spec) {
        CarState s = decode(b);
        if (!s.sane(spec)) throw new IllegalArgumentException("not a state this car can be in");
        return s;
    }

    /** The exact record without the {@link #sane} check: only for bytes we wrote ourselves. */
    public static CarState decode(byte[] b) {
        if (b.length < 2 || b[0] != FORMAT) throw new IllegalArgumentException("not a car state");
        int wheels = b[1] & 0xff;
        if (wheels < 2 || wheels > 16 || b.length != exactBytes(wheels)) throw new IllegalArgumentException("not a car state");
        CarState s = new CarState(wheels);
        decodeInto(b, s);
        return s;
    }

    private static void decodeInto(byte[] b, CarState s) {
        int[] at = {2};
        s.px = getD(b, at); s.py = getD(b, at); s.pz = getD(b, at);
        s.qw = getD(b, at); s.qx = getD(b, at); s.qy = getD(b, at); s.qz = getD(b, at);
        s.vx = getD(b, at); s.vy = getD(b, at); s.vz = getD(b, at);
        s.wx = getD(b, at); s.wy = getD(b, at); s.wz = getD(b, at);
        for (int w = 0; w < s.wheels; w++) s.spin[w] = getD(b, at);
        for (int w = 0; w < s.wheels; w++) s.compression[w] = getD(b, at);
        for (int w = 0; w < s.wheels; w++) s.wear[w] = getD(b, at);
        s.steer = getD(b, at); s.engineSpeed = getD(b, at); s.shiftTimer = getD(b, at); s.reverseTimer = getD(b, at);
        s.fuel = getD(b, at); s.crankTimer = getD(b, at); s.powerScale = getD(b, at); s.topSpeedScale = getD(b, at);
        s.sleepTimer = getD(b, at); s.offWheels = getD(b, at); s.rollLearn = getD(b, at);
        s.gear = getInt(b, at);
        s.flatMask = getInt(b, at);
        int flags = b[at[0]++] & 0xff;
        s.running = (flags & 1) != 0;
        s.engineEnabled = (flags & 2) != 0;
        s.asleep = (flags & 4) != 0;
        s.clutchLocked = (flags & 8) != 0;
        s.occupied = (flags & 16) != 0;
        s.parked = (flags & 32) != 0;
        s.creep = (flags & 64) != 0;
        s.steps = getLong(b, at);
    }

    /** True when every encoded field is bit-identical (the determinism check). */
    public boolean sameBits(CarState o) { return java.util.Arrays.equals(encode(), o.encode()); }

    /**
     * Every field finite and inside what this car can physically reach (speeds, spins, revs, suspension, fuel, wear,
     * gear, a unit quaternion, the world border). Check a decoded state from the network with this before using it;
     * the step itself also bounds any state it is given, so even an unchecked one costs a fixed time.
     */
    public boolean sane(CarSpec spec) {
        if (wheels != spec.wheelCount()) return false;
        double[] all = {px, py, pz, vx, vy, vz, qw, qx, qy, qz, wx, wy, wz, steer, engineSpeed, shiftTimer,
                reverseTimer, fuel, crankTimer, powerScale, topSpeedScale, sleepTimer, offWheels, rollLearn};
        for (double d : all) if (!(d == d && d != Double.POSITIVE_INFINITY && d != Double.NEGATIVE_INFINITY)) return false;
        double qn = qw * qw + qx * qx + qy * qy + qz * qz;
        if (qn < 0.98 || qn > 1.02) return false;
        if (Math.abs(px) > 3.0001e7 || Math.abs(pz) > 3.0001e7 || Math.abs(py) > 1.01e4) return false;
        if (vx * vx + vy * vy + vz * vz > 160 * 160) return false;      // the step clamps to 150, then adds its own push
        if (wx * wx + wy * wy + wz * wz > 64 * spec.maxAngularSpeed * spec.maxAngularSpeed) return false;   // the step clamps to 4×, contacts add some
        if (engineSpeed < 0 || engineSpeed > 2 * spec.redlineRpm * 6.283185307179586 / 60) return false;
        if (gear < -1 || gear == 0 || gear > spec.forwardGears()) return false;
        if (fuel < 0 || fuel > Math.max(spec.fuelCapacity * 4, 1000)) return false;
        if (Math.abs(steer) > spec.maxSteerTan + 1e-9 || powerScale < 0 || powerScale > 4 || topSpeedScale < 0 || topSpeedScale > 4)
            return false;
        for (int i = 0; i < wheels; i++) {
            CarSpec.Wheel w = spec.wheels[i];
            if (!(Math.abs(spin[i]) <= 600) || !(compression[i] >= 0 && compression[i] <= w.restLength + w.radius)
                    || !(wear[i] >= 0 && wear[i] <= 1)) return false;
        }
        return steps >= 0;
    }

    // ------------------------------------------------------------------ compact snapshot (other players)
    public static int snapshotBytes(int wheels) { return 1 + 24 + 8 + 12 + wheels + 2 + 2 + 1 + 1; }

    /**
     * What other players need to draw the car: wheel count, position (exact), rotation (4 × int16), velocity
     * (3 × float), per-wheel compression (byte, 0..0.6 m), steer (int16), rpm (uint16), gear, flags (lights, sounds:
     * running, in a shift). Wheel spin is derived on their side from speed.
     */
    public byte[] snapshot() {
        byte[] b = new byte[snapshotBytes(wheels)];
        int[] at = {0};
        b[at[0]++] = (byte) wheels;
        putD(b, at, px); putD(b, at, py); putD(b, at, pz);
        putShort(b, at, q15(qw)); putShort(b, at, q15(qx)); putShort(b, at, q15(qy)); putShort(b, at, q15(qz));
        putInt(b, at, Float.floatToRawIntBits((float) vx));
        putInt(b, at, Float.floatToRawIntBits((float) vy));
        putInt(b, at, Float.floatToRawIntBits((float) vz));
        for (int w = 0; w < wheels; w++) b[at[0]++] = (byte) Math.max(0, Math.min(255, M.round(compression[w] / 0.6 * 255)));
        putShort(b, at, (int) Math.max(-32767, Math.min(32767, M.round(steer * 16384))));
        putShort(b, at, (int) Math.max(0, Math.min(65535, M.round(rpm()))));
        b[at[0]++] = (byte) gear;
        b[at[0]] = (byte) ((running ? 1 : 0) | (shiftTimer > 0 ? 2 : 0));
        return b;
    }

    /** A drawable copy from a snapshot (simulation-only fields stay zero). */
    public static CarState fromSnapshot(byte[] b) {
        int wheels = b.length > 0 ? b[0] & 0xff : 0;
        if (wheels < 2 || wheels > 16 || b.length != snapshotBytes(wheels)) throw new IllegalArgumentException("not a car snapshot");
        int[] at = {1};
        CarState s = new CarState(wheels);
        s.px = getD(b, at); s.py = getD(b, at); s.pz = getD(b, at);
        s.setRotation(new Quat(getShort(b, at) / 32767.0, getShort(b, at) / 32767.0, getShort(b, at) / 32767.0,
                getShort(b, at) / 32767.0).normalize());
        s.vx = Float.intBitsToFloat(getInt(b, at));
        s.vy = Float.intBitsToFloat(getInt(b, at));
        s.vz = Float.intBitsToFloat(getInt(b, at));
        for (int w = 0; w < wheels; w++) s.compression[w] = (b[at[0]++] & 0xff) / 255.0 * 0.6;
        s.steer = getShort(b, at) / 16384.0;
        s.engineSpeed = (getShort(b, at) & 0xffff) * 6.283185307179586 / 60;
        s.gear = b[at[0]++];
        int flags = b[at[0]];
        s.running = (flags & 1) != 0;
        s.shifting = (flags & 2) != 0;
        return s;
    }

    private static int q15(double v) { return (int) Math.max(-32767, Math.min(32767, M.round(v * 32767))); }

    private static void putD(byte[] b, int[] at, double v) { putLong(b, at, Double.doubleToRawLongBits(v)); }

    private static double getD(byte[] b, int[] at) { return Double.longBitsToDouble(getLong(b, at)); }

    private static void putLong(byte[] b, int[] at, long v) {
        for (int i = 7; i >= 0; i--) b[at[0]++] = (byte) (v >>> (i * 8));
    }

    private static long getLong(byte[] b, int[] at) {
        long v = 0;
        for (int i = 0; i < 8; i++) v = v << 8 | (b[at[0]++] & 0xffL);
        return v;
    }

    private static void putInt(byte[] b, int[] at, int v) {
        for (int i = 3; i >= 0; i--) b[at[0]++] = (byte) (v >>> (i * 8));
    }

    private static int getInt(byte[] b, int[] at) {
        int v = 0;
        for (int i = 0; i < 4; i++) v = v << 8 | (b[at[0]++] & 0xff);
        return v;
    }

    private static void putShort(byte[] b, int[] at, int v) {
        b[at[0]++] = (byte) (v >>> 8);
        b[at[0]++] = (byte) v;
    }

    private static short getShort(byte[] b, int[] at) {
        return (short) ((b[at[0]++] & 0xff) << 8 | (b[at[0]++] & 0xff));
    }
}
