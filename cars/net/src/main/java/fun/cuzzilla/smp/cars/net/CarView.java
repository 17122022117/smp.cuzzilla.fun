package fun.cuzzilla.smp.cars.net;

/**
 * What the net layer sees of a car at the end of step {@link #seq}: pose, motion and the parts the renderer animates.
 * It is a VIEW, built by the physics adapter ({@link CarSim#view}); the simulation's real state is the physics core's
 * own record and travels as opaque exact bytes ({@link CarSim#save}). Watchers get this view in compact form and
 * interpolate it; the server compares views and collides them.
 * Units: blocks (= metres), seconds, radians. Orientation: unit quaternion; car axes as in the physics core and the
 * packs: x = LEFT, y = up, z = forward (Minecraft's own: facing +z, +x is on your left).
 */
public final class CarView {
    public int seq;
    public double px, py, pz;
    public double qx, qy, qz, qw = 1;
    public double vx, vy, vz;
    /** Angular velocity, world frame. */
    public double wx, wy, wz;
    /** The controls held during the step that ended here ({@link CarInput}). */
    public int input;
    /** Where the steering is: tan(steering angle), right positive (it lags the input). */
    public double steer;
    public int wheels = 4;
    /** Per wheel: suspension compression in metres (0 = fully extended; the wire carries 0..0.5) and spin in rad/s. */
    public final double[] compression = new double[Net.MAX_WHEELS];
    public final double[] spin = new double[Net.MAX_WHEELS];
    public double rpm;
    public int gear;
    /** The physics core's flags for the picture and the sound (airborne, skidding per axle, ...): opaque here. */
    public int flags;

    public CarView set(CarView o) {
        seq = o.seq;
        px = o.px;
        py = o.py;
        pz = o.pz;
        qx = o.qx;
        qy = o.qy;
        qz = o.qz;
        qw = o.qw;
        vx = o.vx;
        vy = o.vy;
        vz = o.vz;
        wx = o.wx;
        wy = o.wy;
        wz = o.wz;
        input = o.input;
        steer = o.steer;
        wheels = o.wheels;
        for (int i = 0; i < Net.MAX_WHEELS; i++) {
            compression[i] = o.compression[i];
            spin[i] = o.spin[i];
        }
        rpm = o.rpm;
        gear = o.gear;
        flags = o.flags;
        return this;
    }

    public CarView copy() {
        return new CarView().set(this);
    }

    public double speed() {
        return M.len(vx, vy, vz);
    }

    public boolean finite() {
        double s = px + py + pz + qx + qy + qz + qw + vx + vy + vz + wx + wy + wz + steer + rpm;
        for (int i = 0; i < wheels; i++) {
            s += compression[i] + spin[i];
        }
        return !Double.isNaN(s) && !Double.isInfinite(s);
    }

    /** Standing still (within what the wire can tell apart). */
    public boolean atRest() {
        return vx * vx + vy * vy + vz * vz < 0.02 * 0.02 && wx * wx + wy * wy + wz * wz < 0.02 * 0.02;
    }
}
