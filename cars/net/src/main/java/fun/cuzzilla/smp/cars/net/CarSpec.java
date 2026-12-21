package fun.cuzzilla.smp.cars.net;

/**
 * What the net layer needs to know about a car model: its box (collisions) and its limits (plausibility). Derived from
 * the physics core's CarSpec by the adapter (body box, maxSpeed(), maxAccel(), maxAngular()), never typed a second time.
 */
public final class CarSpec {
    /** kg; {@link Double#POSITIVE_INFINITY} = immovable. */
    public double mass = 1200;
    /**
     * Half extents of the hull box (x = left, y = up, z = forward) and where its centre sits from the car's position
     * (the centre of mass), in the car's frame.
     */
    public double hx = 0.9, hy = 0.7, hz = 2.1, cx, cy = 0.7, cz;
    /** The fastest the car can go on its best surface, m/s (the server allows a little more: downhill, a shove). */
    public double maxSpeed = 32;
    /** The hardest it can speed up or slow down without hitting something, m/s². */
    public double maxAccel = 16;
    /** rad/s, any axis (a spin after a crash included). */
    public double maxAngVel = 12;
    public double restitution = 0.15;
    public double friction = 0.4;

    public CarSpec copy() {
        CarSpec s = new CarSpec();
        s.mass = mass;
        s.hx = hx;
        s.hy = hy;
        s.hz = hz;
        s.cx = cx;
        s.cy = cy;
        s.cz = cz;
        s.maxSpeed = maxSpeed;
        s.maxAccel = maxAccel;
        s.maxAngVel = maxAngVel;
        s.restitution = restitution;
        s.friction = friction;
        return s;
    }
}
