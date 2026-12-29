package fun.cuzzilla.smp.cars.physics;

import java.util.Random;

/**
 * Scripted people drifting on an open pan (docs/DRIFT-PLAN.md § Proof): they see the car late, press whole keys, hold a
 * key a human while, and go by the angle they see, nothing else. One run: reach a speed, start a slide, hold it, maybe
 * swing it to the other side, straighten up.
 */
final class DriftDriver {
    /** How a slide is started. */
    enum Entry { HANDBRAKE, LIFT, POWER }

    /**
     * One kind of driver. {@code delay}: ticks (0.05 s) between the picture and the finger; {@code keep}: the least ticks
     * a steering key stays as it is; {@code lo}, {@code hi}: steers in under lo degrees, against the slide over hi;
     * {@code ahead}: seconds of the angle's movement it anticipates; {@code slip}: the share of its decisions that go
     * wrong (any key); {@code analog}: a stick or a phone's thumb instead of keys; {@code lifts}: also lets the throttle
     * go over this angle (degrees).
     */
    record Kind(String name, int delay, int keep, double lo, double hi, double ahead, double slip, boolean analog, double lifts) {}

    static final Kind NORMAL = new Kind("normal keys", 5, 2, 24, 38, 0.10, 0, false, 999);
    static final Kind GOOD = new Kind("good keys, lifts", 4, 2, 25, 34, 0.20, 0, false, 45);
    static final Kind LATE = new Kind("late", 9, 3, 20, 40, 0, 0, false, 999);
    static final Kind HEAVY = new Kind("over-steering", 6, 9, 28, 32, 0, 0, false, 999);
    static final Kind TAPPING = new Kind("tapping", 5, 1, 24, 38, 0, 0.35, false, 999);
    static final Kind PAD = new Kind("gamepad", 5, 1, 22, 40, 0.10, 0, true, 999);
    static final Kind PHONE = new Kind("phone", 7, 1, 20, 42, 0, 0.10, true, 999);
    static final Kind[] ALL = {NORMAL, GOOD, LATE, HEAVY, TAPPING, PAD, PHONE};

    /** What came of a run: seconds and degrees; speeds in b/s; {@code link}: seconds to the other side (-1 never). */
    record Run(boolean started, double startTime, boolean spun, double held, double angle, double maxAngle, double v0,
               double vEnd, double link, double linkHeld, double straight, double minUp) {}

    final Rig r;
    final Kind k;
    final Random rnd;
    private final double[] seen = new double[64];
    private int now, since, key;
    private double stick;
    boolean trace;

    DriftDriver(CarSpec spec, World world, Kind kind, long seed) {
        r = new Rig(spec, world, new Vec3(0.5, 0, 0.5), 0);
        r.s.occupied = true;
        k = kind;
        rnd = new Random(seed);
    }

    /** The slide's angle, degrees, -180..180, positive in a right-hand slide (it moves toward the left of its nose). */
    static double slide(CarState s) {
        Vec3 v = s.velocity(), f = s.rotation().rotate(Vec3.FORWARD), l = s.rotation().rotate(Vec3.LEFT);
        if (v.x * v.x + v.z * v.z < 1) return 0;
        return Math.toDegrees(Math.atan2(v.x * l.x + v.z * l.z, v.x * f.x + v.z * f.z));
    }

    private double angle() { return seen[(now + 64 - k.delay) % 64]; }

    private double coming() {
        double a = seen[(now + 64 - k.delay) % 64], b = seen[(now + 64 - k.delay - 2) % 64];
        return a + (a - b) * 10 * k.ahead;
    }

    private void step(CarInput in) {
        r.run(1, in);
        now++;
        if (trace) System.out.printf("%5.2f key %+d%s%s v %5.1f angle %+6.1f yaw %+5.2f wheel %+5.2f%n", now / 20.0, in.steer / 127,
                in.throttle > 0 ? " W" : "  ", in.handbrake ? "H" : " ", r.s.speed(), slide(r.s), -r.s.wy, r.s.steer);
        seen[now % 64] = slide(r.s);
    }

    /** The steering (right +) that keeps a slide to {@code side}, as this driver does it. */
    private double steer(int side) {
        double a = coming() * side;
        int want = a < k.lo ? side : a > k.hi ? -side : 0;
        if (k.slip > 0 && rnd.nextDouble() < k.slip) want = rnd.nextInt(3) - 1;
        if (k.analog) {
            double mid = (k.lo + k.hi) / 2, to = Math.max(-1, Math.min(1, (mid - a) / 25)) * side;
            if (k.slip > 0 && rnd.nextDouble() < k.slip) to = rnd.nextDouble() * 2 - 1;
            stick += Math.max(-0.35, Math.min(0.35, to - stick));           // a thumb takes a moment
            return Math.signum(stick) * Math.pow(Math.abs(stick), 1.6);     // the pad's curve (SmpCarInput)
        }
        since++;
        if (want != key && since >= k.keep) { key = want; since = 0; }
        return key;
    }

    /**
     * @param side +1 right, -1 left; @param hold seconds of slide to hold; @param link then the other side for as long
     */
    Run go(Entry e, int side, double from, double hold, boolean link) {
        r.until(1600, t -> TerrainTest.hold(r, from), s -> s.speed() >= from - 0.3);
        r.reset();
        double v0 = r.s.speed();
        // the entry: what a player does, at a human's length
        int len = switch (e) { case HANDBRAKE -> 7; case LIFT -> 8; case POWER -> 0; };
        double max = 0;
        boolean started = false, spun = false;
        int t = 0;
        for (; t < 60 && !started; t++) {
            CarInput in = t < len ? CarInput.of(e == Entry.HANDBRAKE ? 1 : 0, 0, side, e == Entry.HANDBRAKE) : CarInput.of(1, 0, side, false);
            step(in);
            started = slide(r.s) * side >= 15;
        }
        double startTime = t / 20.0;
        key = side;
        stick = side;
        since = 9;
        double sum = 0;
        int held = 0, n = 0;
        boolean live = started;
        double vEnd = 0;
        for (int i = 0; started && i < hold * 20; i++) {
            boolean pulling = e == Entry.HANDBRAKE && t + i < len;
            step(CarInput.of(angle() * side > k.lifts ? 0 : 1, 0, steer(side), pulling));
            double a = slide(r.s) * side;
            max = Math.max(max, Math.abs(a));
            if (Math.abs(a) > 100) spun = true;
            if (a < 10 || a > 75) live = false;
            if (live) { held++; sum += a; n++; vEnd = r.s.speed(); }
        }
        double linkTime = -1, linkHeld = 0;
        if (started && link && !spun && live) {
            int s2 = -side;
            for (int i = 0; i < 60 && linkTime < 0; i++) {              // the other key, held until it has come round
                step(CarInput.of(1, 0, s2, false));
                if (Math.abs(slide(r.s)) > 100) spun = true;
                if (angle() * s2 >= 12) linkTime = (i + 1) / 20.0;
            }
            key = s2;
            stick = s2;
            since = 9;
            boolean on = linkTime >= 0;
            for (int i = 0; linkTime >= 0 && i < hold * 20; i++) {
                step(CarInput.of(angle() * s2 > k.lifts ? 0 : 1, 0, steer(s2), false));
                double a = slide(r.s) * s2;
                max = Math.max(max, Math.abs(a));
                if (Math.abs(a) > 100) spun = true;
                if (a < 8 || a > 75) on = false;
                if (on) linkHeld += 0.05;
            }
        }
        // the way out: everything let go
        double straight = -1;
        for (int i = 0; started && i < 100 && straight < 0; i++) {
            step(CarInput.of(0, 0, 0, false));
            if (Math.abs(slide(r.s)) > 100) spun = true;
            if (Math.abs(slide(r.s)) < 5 && Math.abs(r.s.wy) < 0.3) straight = (i + 1) / 20.0;
        }
        return new Run(started, startTime, spun, held / 20.0, n > 0 ? sum / n : 0, max, v0, vEnd, linkTime, linkHeld, straight, r.minUp);
    }
}
