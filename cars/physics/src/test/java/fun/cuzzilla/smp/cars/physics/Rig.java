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
    double groundY() { return s.py - s.rotation().rotate(spec.comOffset()).y; }

    static CarInput throttle(double t) { return CarInput.of(t, 0, 0, false); }

    static CarInput brake(double b) { return CarInput.of(0, b, 0, false); }

    static CarInput steer(double t, double st) { return CarInput.of(t, 0, st, false); }

    /** A 6-wheel truck: steered front axle, two driven rear axles with dual tyres (the launch set's heavy truck). */
    static CarSpec truck() {
        CarSpec t = new CarSpec();
        t.id = "truck";
        t.mass = 5200;
        t.comY = 0.95;
        t.body = new double[]{-1.25, -0.05, -3.6, 1.25, 1.9, 2.2, -1.25, 0.15, 2.2, 1.25, 1.5, 3.4};
        double y = -0.135, r = 0.5;                                  // centre of mass 0.95 above the ground at rest
        t.wheels = new CarSpec.Wheel[]{
                new CarSpec.Wheel(1.05, y, 2.3, 1, 0, 9000, false), new CarSpec.Wheel(-1.05, y, 2.3, 1, 0, 9000, false),
                new CarSpec.Wheel(1.05, y, -1.2, 0, 0.25, 7000, true), new CarSpec.Wheel(-1.05, y, -1.2, 0, 0.25, 7000, true),
                new CarSpec.Wheel(1.05, y, -2.6, 0, 0.25, 7000, true), new CarSpec.Wheel(-1.05, y, -2.6, 0, 0.25, 7000, true)};
        for (CarSpec.Wheel w : t.wheels) {
            w.radius = r;
            w.inertia = 6;
            w.spring = 75000;
            w.damper = 7500;
            w.restLength = 0.5;
            w.maxCompression = 0.45;
            if (w.z < 0) w.tyres = 2;
        }
        t.axles = new CarSpec.Axle[]{new CarSpec.Axle(0, 1, 40000, 0), new CarSpec.Axle(2, 3, 30000, 150),
                new CarSpec.Axle(4, 5, 30000, 150)};
        t.torqueScale = 4.5;
        t.gears = new double[]{7.0, 4.2, 2.7, 1.8, 1.3, 1.0, 0.8};      // a truck's low first gear: climbs a block step
        t.engineInertia = 0.8;
        t.clutchNm = 2600;
        t.finalDrive = 4.6;
        t.redlineRpm = 4200;
        t.shiftUpRpm = 3800;
        t.shiftDownRpm = 1500;
        t.torqueRpm = new double[]{800, 1400, 2200, 3200, 4200};
        t.idleRpm = 700;
        t.clutchEngageRpm = 1300;
        t.topSpeed = 22;
        t.handbrakeNm = 9000;
        t.drag = 1.2;
        t.angularDamping = 600;
        return t.finish();
    }
}
