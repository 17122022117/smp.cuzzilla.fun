package fun.cuzzilla.smp.cars.physics;

import java.util.function.IntFunction;

/** Test helper: one car in one world, driven by a scripted input per tick, with the numbers tests look at. */
final class Rig {
    final CarSpec spec;
    final CarSim sim;
    final World world;
    final CarState s;

    Rig(CarSpec spec, World world, Vec3 origin, double yaw) {
        this.spec = spec;
        this.sim = new CarSim(spec, Surfaces.standard());
        this.world = world;
        this.s = CarState.spawn(spec, origin, yaw, spec.fuelCapacity);
    }

    Rig(World world) { this(CarSpec.sedan(), world, new Vec3(0.5, 0, 0.5), 0); }

    static Rig flat(int surface) { return new Rig(new GridWorld(surface)); }

    Rig run(int ticks, CarInput in) { return run(ticks, t -> in); }

    Rig run(int ticks, IntFunction<CarInput> in) {
        for (int t = 0; t < ticks; t++) {
            sim.tick(s, in.apply(t), world);
            observe();
        }
        return this;
    }

    /** Runs until the condition holds (or the limit), returns ticks used (-1 = never). */
    int until(int limit, IntFunction<CarInput> in, java.util.function.Predicate<CarState> done) {
        for (int t = 0; t < limit; t++) {
            sim.tick(s, in.apply(t), world);
            observe();
            if (done.test(s)) return t + 1;
        }
        return -1;
    }

    // --- observations since the last reset
    double maxSpeed, minUp = 1, maxImpact, maxPen;
    boolean nan;

    void reset() { maxSpeed = 0; minUp = 1; maxImpact = 0; maxPen = 0; nan = false; }

    private void observe() {
        maxSpeed = Math.max(maxSpeed, s.speed());
        minUp = Math.min(minUp, up());
        maxImpact = Math.max(maxImpact, s.impact);
        if (Double.isNaN(s.px + s.py + s.pz + s.vx + s.vy + s.vz + s.qw + s.wx + s.wy + s.wz)) nan = true;
    }

    double up() { return s.rotation().rotate(Vec3.UP).y; }

    Vec3 fwd() { return s.rotation().rotate(Vec3.FORWARD); }

    double fwdSpeed() { return s.velocity().dot(fwd()); }

    /** Angle (deg) between where the car points and where it goes, on the ground plane. */
    double driftAngle() {
        Vec3 f = fwd(), v = s.velocity();
        double hv = Math.hypot(v.x, v.z);
        if (hv < 1) return 0;
        double c = (f.x * v.x + f.z * v.z) / (Math.hypot(f.x, f.z) * hv);
        return Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, c))));
    }

    /** Heading (deg, Minecraft yaw). */
    double yaw() { Vec3 f = fwd(); return Math.toDegrees(Math.atan2(-f.x, f.z)); }

    double penetration() { return sim.maxPenetration(s, world); }

    /** The car's origin on the ground (model space origin) height. */
    /** The height of the ground point under the model origin (what spawn took), from the body pose. */
    double groundY() { return s.py - s.rotation().rotate(spec.comOffset().add(new Vec3(0, spec.originHeight, 0))).y; }

    static CarInput throttle(double t) { return CarInput.of(t, 0, 0, false); }

    static CarInput brake(double b) { return CarInput.of(0, b, 0, false); }

    static CarInput steer(double t, double st) { return CarInput.of(t, 0, st, false); }

    /** A 6-wheel truck: steered front axle, two driven rear axles with dual tyres (the launch set's heavy truck). */
    static CarSpec truck() { return Cars.longhauler(); }
}
