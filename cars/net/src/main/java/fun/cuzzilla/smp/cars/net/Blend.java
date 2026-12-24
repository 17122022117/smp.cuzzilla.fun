package fun.cuzzilla.smp.cars.net;

/**
 * Error-offset smoothing (docs/CARS-PLAN.md § Netcode, "Corrections without rubber-banding").
 *
 * When the simulated body is moved (a server correction, late snapshots after a stall), the body snaps at once but the
 * drawn car does not: the difference "where it was drawn − where the body now is" goes into this offset, and the offset
 * eases to zero over a fixed time. It starts with the velocity difference too, so the drawn car's position AND velocity
 * are continuous through the snap, and it arrives with zero rate, so there is no second kink at the end: all the eye
 * gets is a short, smooth acceleration. The curve is the cubic from (offset, rate) to (0, 0) over {@link #duration}.
 * Position offset in blocks, rotation offset as a rotation vector (radians), applied on top of the body's pose.
 */
public final class Blend {
    /**
     * Seconds until an offset of up to a block is gone (it then moves at most 1.5/duration blocks a second). Bigger
     * ones get {@link #perBlock} more for every further block, up to {@link #longest}: catching up fast reads better
     * than a jump, but only up to a point.
     */
    public double duration = 0.28, perBlock = 0.05, longest = 0.7;
    /** Beyond these the snap is shown as it is (a teleport must not glide across the map). */
    public double maxPos = 12, maxRot = 1.6;
    /** The velocity carried into the blend is capped: a huge Δv (a crash) should read as a hit, not as a long slide. */
    public double maxVel = 12, maxSpin = 6;

    public double px, py, pz, pvx, pvy, pvz;
    public double rx, ry, rz, rvx, rvy, rvz;
    private final double[] t = new double[4], u = new double[4];
    private final double[] from = new double[12];   // offset and rate when the current ease began
    private double at = -1;                          // seconds into the ease; < 0 = nothing to do
    private double span;                             // how long this ease takes
    private double room;                             // this ease may be this big (see expect)

    /**
     * The next move is no teleport however big it is, up to {@code blocks}: a car handed back at speed goes from the
     * present onto its playback's past, which is its speed × the playback's lag behind it (30 m/s at ping 250: 13
     * blocks, past {@link #maxPos}; it was shown as a jump back).
     */
    public void expect(double blocks) {
        room = Math.max(room, blocks);
    }

    /**
     * The body went from {@code before} to {@code after} (same instant). Call with the two states; the drawn pose stays put.
     */
    public void moved(CarView before, CarView after) {
        px += before.px - after.px;
        py += before.py - after.py;
        pz += before.pz - after.pz;
        pvx += before.vx - after.vx;
        pvy += before.vy - after.vy;
        pvz += before.vz - after.vz;
        // rotation: drawn = offset ⊗ body, so the new offset is (old offset ⊗ before) ⊗ after⁻¹
        M.fromRotVec(rx, ry, rz, t);
        M.mul(t[0], t[1], t[2], t[3], before.qx, before.qy, before.qz, before.qw, u);
        M.mul(u[0], u[1], u[2], u[3], M.neg(after.qx), M.neg(after.qy), M.neg(after.qz), after.qw, t);
        M.normalize(t);
        M.toRotVec(t[0], t[1], t[2], t[3], u);
        rx = u[0];
        ry = u[1];
        rz = u[2];
        rvx += before.wx - after.wx;
        rvy += before.wy - after.wy;
        rvz += before.wz - after.wz;
        limit();
    }

    /** Let the ease that just began take at least this long (a handover: gentle matters more than quick). */
    public void stretch(double seconds) {
        if (at >= 0) {
            span = Math.max(span, seconds);
        }
    }

    /** Give the offset a velocity (a predicted shove on a car someone else simulates). */
    public void kick(double dvx, double dvy, double dvz) {
        pvx += dvx;
        pvy += dvy;
        pvz += dvz;
        limit();
    }

    private void limit() {
        if (M.len(px, py, pz) > Math.max(maxPos, room) || M.len(rx, ry, rz) > maxRot) {
            clear();
            return;
        }
        double v = M.len(pvx, pvy, pvz);
        if (v > maxVel) {
            double k = maxVel / v;
            pvx *= k;
            pvy *= k;
            pvz *= k;
        }
        double w = M.len(rvx, rvy, rvz);
        if (w > maxSpin) {
            double k = maxSpin / w;
            rvx *= k;
            rvy *= k;
            rvz *= k;
        }
        from[0] = px; from[1] = py; from[2] = pz; from[3] = pvx; from[4] = pvy; from[5] = pvz;
        from[6] = rx; from[7] = ry; from[8] = rz; from[9] = rvx; from[10] = rvy; from[11] = rvz;
        // (a little more on top of a long, gentle ease that is under way must not cut it short)
        double left = at >= 0 ? span - at : 0;
        at = 0;
        span = Math.max(left, Math.min(longest, duration + perBlock * Math.max(0, M.len(px, py, pz) - 1)));
    }

    public void clear() {
        px = py = pz = pvx = pvy = pvz = rx = ry = rz = rvx = rvy = rvz = 0;
        at = -1;
        room = 0;
    }

    /** Move along the ease by dt seconds (exact for any frame rate: the curve is evaluated, not integrated). */
    public void advance(double dt) {
        if (at < 0 || dt <= 0) {
            return;
        }
        at += dt;
        if (at >= span) {
            clear();
            return;
        }
        double T = span, s = at / T, s2 = s * s, s3 = s2 * s;
        double h0 = 2 * s3 - 3 * s2 + 1, h1 = (s3 - 2 * s2 + s) * T;          // position weights
        double d0 = (6 * s2 - 6 * s) / T, d1 = 3 * s2 - 4 * s + 1;            // rate weights
        px = h0 * from[0] + h1 * from[3]; pvx = d0 * from[0] + d1 * from[3];
        py = h0 * from[1] + h1 * from[4]; pvy = d0 * from[1] + d1 * from[4];
        pz = h0 * from[2] + h1 * from[5]; pvz = d0 * from[2] + d1 * from[5];
        rx = h0 * from[6] + h1 * from[9]; rvx = d0 * from[6] + d1 * from[9];
        ry = h0 * from[7] + h1 * from[10]; rvy = d0 * from[7] + d1 * from[10];
        rz = h0 * from[8] + h1 * from[11]; rvz = d0 * from[8] + d1 * from[11];
    }

    /** Blocks between the drawn car and its body. */
    public double size() {
        return M.len(px, py, pz);
    }

    public boolean active() {
        return at >= 0;
    }

    /** Put the offset on top of a body pose (position, orientation and the velocity the eye sees). */
    public void apply(CarView pose) {
        pose.px += px;
        pose.py += py;
        pose.pz += pz;
        pose.vx += pvx;
        pose.vy += pvy;
        pose.vz += pvz;
        if (rx != 0 || ry != 0 || rz != 0) {
            M.fromRotVec(rx, ry, rz, t);
            M.mul(t[0], t[1], t[2], t[3], pose.qx, pose.qy, pose.qz, pose.qw, u);
            M.normalize(u);
            pose.qx = u[0];
            pose.qy = u[1];
            pose.qz = u[2];
            pose.qw = u[3];
        }
    }
}
