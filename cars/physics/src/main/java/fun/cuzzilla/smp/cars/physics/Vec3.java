package fun.cuzzilla.smp.cars.physics;

/**
 * An immutable 3D vector (blocks = metres). Only IEEE-exact operations (+ - * / sqrt), so the server (HotSpot) and the
 * browser client (TeaVM → Wasm) compute bit-identical results (docs/CARS-PLAN.md § Determinism).
 */
public final class Vec3 {
    public static final Vec3 ZERO = new Vec3(0, 0, 0);
    public static final Vec3 UP = new Vec3(0, 1, 0);
    /**
     * Car-local axes follow Minecraft's right-handed world (y up): z = forward, y = up, x = LEFT (facing south (+z), east
     * (+x) is on your left). So the car's right is -x.
     */
    public static final Vec3 LEFT = new Vec3(1, 0, 0), RIGHT = new Vec3(-1, 0, 0);
    public static final Vec3 FORWARD = new Vec3(0, 0, 1);

    public final double x, y, z;

    public Vec3(double x, double y, double z) {
        this.x = x;
        this.y = y;
        this.z = z;
    }

    public Vec3 add(Vec3 o) { return new Vec3(x + o.x, y + o.y, z + o.z); }

    public Vec3 sub(Vec3 o) { return new Vec3(x - o.x, y - o.y, z - o.z); }

    public Vec3 scale(double k) { return new Vec3(x * k, y * k, z * k); }

    /** this + o * k */
    public Vec3 addScaled(Vec3 o, double k) { return new Vec3(x + o.x * k, y + o.y * k, z + o.z * k); }

    public double dot(Vec3 o) { return x * o.x + y * o.y + z * o.z; }

    public Vec3 cross(Vec3 o) { return new Vec3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x); }

    public double lengthSq() { return x * x + y * y + z * z; }

    public double length() { return Math.sqrt(lengthSq()); }

    /** Unit vector, or ZERO for a (near) zero vector. */
    public Vec3 normalize() {
        double l = length();
        return l < 1e-12 ? ZERO : new Vec3(x / l, y / l, z / l);
    }

    /** Component-wise product (body-frame inertia). */
    public Vec3 mul(Vec3 o) { return new Vec3(x * o.x, y * o.y, z * o.z); }

    /** Component-wise quotient (body-frame inverse inertia). */
    public Vec3 div(Vec3 o) { return new Vec3(x / o.x, y / o.y, z / o.z); }

    @Override
    public String toString() { return "(" + x + ", " + y + ", " + z + ")"; }
}
