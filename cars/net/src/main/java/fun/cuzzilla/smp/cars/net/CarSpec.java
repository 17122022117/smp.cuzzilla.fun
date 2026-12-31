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
    /**
     * The body's boxes in the car's frame about the centre of mass, 6 numbers each (min xyz, max xyz): the physics
     * spec's own. Empty = the hull box alone.
     */
    public double[] boxes = new double[0];
    /** Added to every half extent (the server's "was it near enough to have touched" check). */
    public double grow;
    /**
     * This car and any other go through each other (drift together, docs/DRIFT-PLAN.md): no push, no crash, no joint
     * simulation, on the server and in every client (S_ADD carries it). One of the two having it is enough.
     */
    public boolean apart;
    public double restitution = 0.15;
    public double friction = 0.4;

    public int boxCount() {
        return boxes.length < 6 ? 1 : boxes.length / 6;
    }

    /** Box i for a car at (px, py, pz) with axes u: its world centre (returned) and half extents (into e). */
    public fun.cuzzilla.smp.cars.physics.Vec3 box(int i, double px, double py, double pz, fun.cuzzilla.smp.cars.physics.Vec3[] u, double[] e) {
        double lx = cx, ly = cy, lz = cz;
        e[0] = hx + grow;
        e[1] = hy + grow;
        e[2] = hz + grow;
        if (boxes.length >= 6) {
            int o = i * 6;
            lx = (boxes[o] + boxes[o + 3]) / 2;
            ly = (boxes[o + 1] + boxes[o + 4]) / 2;
            lz = (boxes[o + 2] + boxes[o + 5]) / 2;
            e[0] = (boxes[o + 3] - boxes[o]) / 2 + grow;
            e[1] = (boxes[o + 4] - boxes[o + 1]) / 2 + grow;
            e[2] = (boxes[o + 5] - boxes[o + 2]) / 2 + grow;
        }
        return new fun.cuzzilla.smp.cars.physics.Vec3(px + u[0].x * lx + u[1].x * ly + u[2].x * lz, py + u[0].y * lx + u[1].y * ly + u[2].y * lz,
                pz + u[0].z * lx + u[1].z * ly + u[2].z * lz);
    }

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
        s.boxes = boxes.clone();
        s.grow = grow;
        s.apart = apart;
        s.restitution = restitution;
        s.friction = friction;
        return s;
    }
}
