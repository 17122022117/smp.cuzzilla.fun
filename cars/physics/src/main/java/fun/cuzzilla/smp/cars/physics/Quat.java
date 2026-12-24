package fun.cuzzilla.smp.cars.physics;

/**
 * An immutable unit quaternion: the car body's orientation (car-local → world). The step never uses trigonometry; only
 * {@link #fromYawDegrees} does, and it's for spawning (the spawn state then travels exactly, see {@link CarState}).
 */
public final class Quat {
    public static final Quat IDENTITY = new Quat(1, 0, 0, 0);

    public final double w, x, y, z;

    public Quat(double w, double x, double y, double z) {
        this.w = w;
        this.x = x;
        this.y = y;
        this.z = z;
    }

    /**
     * Yaw only, in Minecraft's convention (0 = facing +Z/south, 90 = facing -X/west). Uses StrictMath: call it where the
     * car is created (one side), never inside the step.
     */
    public static Quat fromYawDegrees(double yaw) {
        double half = StrictMath.toRadians(M.neg(yaw)) * 0.5;      // MC yaw turns clockwise seen from above
        return new Quat(StrictMath.cos(half), 0, StrictMath.sin(half), 0);
    }

    /** Rotation about a unit axis by an angle (radians); setup only (StrictMath), like {@link #fromYawDegrees}. */
    public static Quat axisAngle(Vec3 axis, double radians) {
        Vec3 a = axis.normalize();
        double s = StrictMath.sin(radians * 0.5);
        return new Quat(StrictMath.cos(radians * 0.5), a.x * s, a.y * s, a.z * s);
    }

    public Quat mul(Quat o) {
        return new Quat(
                w * o.w - x * o.x - y * o.y - z * o.z,
                w * o.x + x * o.w + y * o.z - z * o.y,
                w * o.y - x * o.z + y * o.w + z * o.x,
                w * o.z + x * o.y - y * o.x + z * o.w);
    }

    public Quat conj() { return new Quat(w, M.neg(x), M.neg(y), M.neg(z)); }

    /** Rotates a car-local vector into the world: v + 2w(u×v) + 2u×(u×v). */
    public Vec3 rotate(Vec3 v) {
        double tx = 2 * (y * v.z - z * v.y), ty = 2 * (z * v.x - x * v.z), tz = 2 * (x * v.y - y * v.x);
        return new Vec3(v.x + w * tx + (y * tz - z * ty), v.y + w * ty + (z * tx - x * tz), v.z + w * tz + (x * ty - y * tx));
    }

    /** Rotates a world vector into the car's frame. */
    public Vec3 unrotate(Vec3 v) { return conj().rotate(v); }

    /** One explicit step of dq/dt = ½ (0, ω) q with a world-frame angular velocity, renormalised. */
    public Quat integrate(Vec3 omega, double dt) {
        double h = 0.5 * dt;
        Quat dq = new Quat(0, omega.x * h, omega.y * h, omega.z * h).mul(this);
        return new Quat(w + dq.w, x + dq.x, y + dq.y, z + dq.z).normalize();
    }

    public Quat normalize() {
        double l = Math.sqrt(w * w + x * x + y * y + z * z);
        return l < 1e-12 ? IDENTITY : new Quat(w / l, x / l, y / l, z / l);
    }

    @Override
    public String toString() { return "[" + w + ", " + x + ", " + y + ", " + z + "]"; }
}
