package fun.cuzzilla.smp.cars.net;

/** Small vector/quaternion helpers on plain doubles (no allocation in the hot paths, same results on HotSpot and Wasm). */
public final class M {
    private M() {
    }

    public static double clamp(double v, double lo, double hi) {
        return v < lo ? lo : v > hi ? hi : v;
    }

    public static double len(double x, double y, double z) {
        return Math.sqrt(x * x + y * y + z * z);
    }

    /** out = q ⊗ v ⊗ q⁻¹ for the unit quaternion (qx,qy,qz,qw). */
    public static void rotate(double qx, double qy, double qz, double qw, double vx, double vy, double vz, double[] out) {
        // t = 2 q × v ; v' = v + w t + q × t
        double tx = 2 * (qy * vz - qz * vy), ty = 2 * (qz * vx - qx * vz), tz = 2 * (qx * vy - qy * vx);
        out[0] = vx + qw * tx + (qy * tz - qz * ty);
        out[1] = vy + qw * ty + (qz * tx - qx * tz);
        out[2] = vz + qw * tz + (qx * ty - qy * tx);
    }

    /** The inverse rotation (world → body). */
    public static void unrotate(double qx, double qy, double qz, double qw, double vx, double vy, double vz, double[] out) {
        rotate(-qx, -qy, -qz, qw, vx, vy, vz, out);
    }

    /** out = a ⊗ b (apply b first, then a), as {x,y,z,w}. out may alias neither input array. */
    public static void mul(double ax, double ay, double az, double aw, double bx, double by, double bz, double bw, double[] out) {
        out[0] = aw * bx + ax * bw + ay * bz - az * by;
        out[1] = aw * by - ax * bz + ay * bw + az * bx;
        out[2] = aw * bz + ax * by - ay * bx + az * bw;
        out[3] = aw * bw - ax * bx - ay * by - az * bz;
    }

    public static void normalize(double[] q) {
        double l = Math.sqrt(q[0] * q[0] + q[1] * q[1] + q[2] * q[2] + q[3] * q[3]);
        if (l < 1e-12) {
            q[0] = q[1] = q[2] = 0;
            q[3] = 1;
        } else {
            q[0] /= l;
            q[1] /= l;
            q[2] /= l;
            q[3] /= l;
        }
    }

    /** Rotation vector (axis × angle, radians) → unit quaternion {x,y,z,w}. */
    public static void fromRotVec(double rx, double ry, double rz, double[] out) {
        double a = len(rx, ry, rz);
        if (a < 1e-9) {
            out[0] = rx * 0.5;
            out[1] = ry * 0.5;
            out[2] = rz * 0.5;
            out[3] = 1;
            normalize(out);
            return;
        }
        double s = Math.sin(a * 0.5) / a;
        out[0] = rx * s;
        out[1] = ry * s;
        out[2] = rz * s;
        out[3] = Math.cos(a * 0.5);
    }

    /** Unit quaternion → rotation vector (the short way round), as {x,y,z}. */
    public static void toRotVec(double qx, double qy, double qz, double qw, double[] out) {
        if (qw < 0) {
            qx = -qx;
            qy = -qy;
            qz = -qz;
            qw = -qw;
        }
        double s = len(qx, qy, qz);
        if (s < 1e-9) {
            out[0] = 2 * qx;
            out[1] = 2 * qy;
            out[2] = 2 * qz;
            return;
        }
        double a = 2 * Math.atan2(s, qw);
        out[0] = qx / s * a;
        out[1] = qy / s * a;
        out[2] = qz / s * a;
    }

    /** The angle (radians, 0..π) between two orientations. */
    public static double angle(double ax, double ay, double az, double aw, double bx, double by, double bz, double bw) {
        double d = Math.abs(ax * bx + ay * by + az * bz + aw * bw);
        return d >= 1 ? 0 : 2 * Math.acos(d);
    }

    /** Normalised lerp along the short arc; fine for the small steps between two snapshots. out = {x,y,z,w}. */
    public static void nlerp(double ax, double ay, double az, double aw, double bx, double by, double bz, double bw, double t, double[] out) {
        if (ax * bx + ay * by + az * bz + aw * bw < 0) {
            bx = -bx;
            by = -by;
            bz = -bz;
            bw = -bw;
        }
        out[0] = ax + (bx - ax) * t;
        out[1] = ay + (by - ay) * t;
        out[2] = az + (bz - az) * t;
        out[3] = aw + (bw - aw) * t;
        normalize(out);
    }

    /** Yaw about +Y of the car's forward axis (+Z), radians; 0 = facing +Z, positive turns towards +X (the car's left). */
    public static double yaw(double qx, double qy, double qz, double qw) {
        double fx = 2 * (qx * qz + qw * qy), fz = 1 - 2 * (qx * qx + qy * qy);
        return Math.atan2(fx, fz);
    }
}
