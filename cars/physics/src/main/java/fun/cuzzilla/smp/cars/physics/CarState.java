package fun.cuzzilla.smp.cars.physics;

/**
 * One car's full simulation state. {@link #encode()} is exact (every double's bits), so a server correction puts the
 * driver's client back on precisely the server's state and both continue identically. {@link #snapshot()} is the
 * compact form for other players, who only interpolate.
 */
public final class CarState {
    public static final int WHEELS = 4;

    // rigid body (world frame)
    public double px, py, pz;
    public double qw = 1, qx, qy, qz;
    public double vx, vy, vz;
    public double wx, wy, wz;
    // wheels
    public final double[] spin = new double[WHEELS];        // rad/s
    public final double[] compression = new double[WHEELS]; // m (0 = fully extended / airborne)
    public final double[] wear = new double[WHEELS];        // 0 new .. 1 worn out
    // drivetrain
    public double steer;      // current tan(steering angle), right positive
    public double rpm;
    public int gear = 1;      // 1..n forward, -1 reverse, 0 neutral
    public double shiftTimer, reverseTimer;
    public double fuel;
    public long ticks;

    // --- outputs of the last tick (not encoded: recomputed by the next tick; for sounds, marks, damage)
    /** Largest collision impulse during the last tick (N·s); the server turns it into damage. */
    public transient double impact;
    /** Per wheel: on the ground last substep, and its sliding speed (m/s) for skid sounds and marks. */
    public final transient boolean[] grounded = new boolean[WHEELS];
    public final transient double[] slip = new double[WHEELS];

    public Vec3 position() { return new Vec3(px, py, pz); }

    public Quat rotation() { return new Quat(qw, qx, qy, qz); }

    public Vec3 velocity() { return new Vec3(vx, vy, vz); }

    public Vec3 angularVelocity() { return new Vec3(wx, wy, wz); }

    public double speed() { return Math.sqrt(vx * vx + vy * vy + vz * vz); }

    public void setPosition(Vec3 p) { px = p.x; py = p.y; pz = p.z; }

    public void setRotation(Quat q) { qw = q.w; qx = q.x; qy = q.y; qz = q.z; }

    public void setVelocity(Vec3 v) { vx = v.x; vy = v.y; vz = v.z; }

    public void setAngularVelocity(Vec3 w) { wx = w.x; wy = w.y; wz = w.z; }

    /** A parked car at a position, facing a yaw (Minecraft degrees), with a fuel amount. */
    public static CarState spawn(Vec3 pos, double yawDegrees, double fuel) {
        CarState s = new CarState();
        s.setPosition(pos);
        s.setRotation(Quat.fromYawDegrees(yawDegrees));
        s.fuel = fuel;
        return s;
    }

    public CarState copy() {
        CarState c = new CarState();
        c.copyFrom(this);
        return c;
    }

    public void copyFrom(CarState o) {
        px = o.px; py = o.py; pz = o.pz;
        qw = o.qw; qx = o.qx; qy = o.qy; qz = o.qz;
        vx = o.vx; vy = o.vy; vz = o.vz;
        wx = o.wx; wy = o.wy; wz = o.wz;
        System.arraycopy(o.spin, 0, spin, 0, WHEELS);
        System.arraycopy(o.compression, 0, compression, 0, WHEELS);
        System.arraycopy(o.wear, 0, wear, 0, WHEELS);
        steer = o.steer; rpm = o.rpm; gear = o.gear; shiftTimer = o.shiftTimer; reverseTimer = o.reverseTimer;
        fuel = o.fuel; ticks = o.ticks;
        impact = o.impact;
        System.arraycopy(o.grounded, 0, grounded, 0, WHEELS);
        System.arraycopy(o.slip, 0, slip, 0, WHEELS);
    }

    // ------------------------------------------------------------------ exact encoding
    private static final int DOUBLES = 13 + 3 * WHEELS + 5;   // body 13, wheels 12, steer rpm shift reverse fuel
    public static final int EXACT_BYTES = 1 + DOUBLES * 8 + 1 + 8;

    /** Exact state (every bit), for corrections and for saving a car. */
    public byte[] encode() {
        byte[] b = new byte[EXACT_BYTES];
        int[] at = {0};
        b[at[0]++] = 1;                                        // format version
        for (double d : doubles()) putLong(b, at, Double.doubleToRawLongBits(d));
        b[at[0]++] = (byte) gear;
        putLong(b, at, ticks);
        return b;
    }

    public static CarState decode(byte[] b) {
        if (b.length != EXACT_BYTES || b[0] != 1) throw new IllegalArgumentException("not a car state");
        int[] at = {1};
        double[] d = new double[DOUBLES];
        for (int i = 0; i < DOUBLES; i++) d[i] = Double.longBitsToDouble(getLong(b, at));
        CarState s = new CarState();
        int i = 0;
        s.px = d[i++]; s.py = d[i++]; s.pz = d[i++];
        s.qw = d[i++]; s.qx = d[i++]; s.qy = d[i++]; s.qz = d[i++];
        s.vx = d[i++]; s.vy = d[i++]; s.vz = d[i++];
        s.wx = d[i++]; s.wy = d[i++]; s.wz = d[i++];
        for (int w = 0; w < WHEELS; w++) s.spin[w] = d[i++];
        for (int w = 0; w < WHEELS; w++) s.compression[w] = d[i++];
        for (int w = 0; w < WHEELS; w++) s.wear[w] = d[i++];
        s.steer = d[i++]; s.rpm = d[i++]; s.shiftTimer = d[i++]; s.reverseTimer = d[i++]; s.fuel = d[i];
        s.gear = b[at[0]++];
        s.ticks = getLong(b, at);
        return s;
    }

    private double[] doubles() {
        double[] d = new double[DOUBLES];
        int i = 0;
        d[i++] = px; d[i++] = py; d[i++] = pz;
        d[i++] = qw; d[i++] = qx; d[i++] = qy; d[i++] = qz;
        d[i++] = vx; d[i++] = vy; d[i++] = vz;
        d[i++] = wx; d[i++] = wy; d[i++] = wz;
        for (int w = 0; w < WHEELS; w++) d[i++] = spin[w];
        for (int w = 0; w < WHEELS; w++) d[i++] = compression[w];
        for (int w = 0; w < WHEELS; w++) d[i++] = wear[w];
        d[i++] = steer; d[i++] = rpm; d[i++] = shiftTimer; d[i++] = reverseTimer; d[i] = fuel;
        return d;
    }

    /** True when every encoded field is bit-identical (the determinism check). */
    public boolean sameBits(CarState o) { return java.util.Arrays.equals(encode(), o.encode()); }

    // ------------------------------------------------------------------ compact snapshot (other players)
    public static final int SNAPSHOT_BYTES = 24 + 8 + 12 + 4 + 4 + 2 + 1;

    /**
     * What other players need to draw the car: position (exact), rotation (4 × int16), velocity (3 × float), wheel spin
     * angle is derived on their side from speed; per-wheel compression (4 × byte, 0..0.5 m), steer (int16), rpm (uint16),
     * gear.
     */
    public byte[] snapshot() {
        byte[] b = new byte[SNAPSHOT_BYTES];
        int[] at = {0};
        putLong(b, at, Double.doubleToRawLongBits(px));
        putLong(b, at, Double.doubleToRawLongBits(py));
        putLong(b, at, Double.doubleToRawLongBits(pz));
        putShort(b, at, q15(qw)); putShort(b, at, q15(qx)); putShort(b, at, q15(qy)); putShort(b, at, q15(qz));
        putInt(b, at, Float.floatToRawIntBits((float) vx));
        putInt(b, at, Float.floatToRawIntBits((float) vy));
        putInt(b, at, Float.floatToRawIntBits((float) vz));
        for (int w = 0; w < WHEELS; w++) b[at[0]++] = (byte) Math.max(0, Math.min(255, Math.round(compression[w] / 0.5 * 255)));
        putShort(b, at, (int) Math.max(-32767, Math.min(32767, Math.round(steer * 16384))));
        putShort(b, at, (int) Math.max(0, Math.min(65535, Math.round(rpm))));
        b[at[0]] = (byte) gear;
        return b;
    }

    /** A drawable copy from a snapshot (simulation-only fields stay zero). */
    public static CarState fromSnapshot(byte[] b) {
        if (b.length != SNAPSHOT_BYTES) throw new IllegalArgumentException("not a car snapshot");
        int[] at = {0};
        CarState s = new CarState();
        s.px = Double.longBitsToDouble(getLong(b, at));
        s.py = Double.longBitsToDouble(getLong(b, at));
        s.pz = Double.longBitsToDouble(getLong(b, at));
        Quat q = new Quat(getShort(b, at) / 32767.0, getShort(b, at) / 32767.0, getShort(b, at) / 32767.0,
                getShort(b, at) / 32767.0).normalize();
        s.setRotation(q);
        s.vx = Float.intBitsToFloat(getInt(b, at));
        s.vy = Float.intBitsToFloat(getInt(b, at));
        s.vz = Float.intBitsToFloat(getInt(b, at));
        for (int w = 0; w < WHEELS; w++) s.compression[w] = (b[at[0]++] & 0xff) / 255.0 * 0.5;
        s.steer = getShort(b, at) / 16384.0;
        s.rpm = getShort(b, at) & 0xffff;
        s.gear = b[at[0]];
        return s;
    }

    private static int q15(double v) { return (int) Math.max(-32767, Math.min(32767, Math.round(v * 32767))); }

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
