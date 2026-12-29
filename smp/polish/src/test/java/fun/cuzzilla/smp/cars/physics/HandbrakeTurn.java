package fun.cuzzilla.smp.cars.physics;

/**
 * One handbrake turn as people do it (the owner, 2026-12-27: "unusable" in racing): at a speed, a full key and the
 * handbrake for some ticks, then the driver catches the slide by eye, late, with whole keys or a stick.
 */
final class HandbrakeTurn {
    /**
     * After the pull: {@code delay} ticks between the picture and the finger; steers against the slide over
     * {@code over} degrees; {@code gas}: W stays down; {@code catches}: false = keeps holding the key into the turn.
     */
    enum Driver {
        KEYS(5, 12, true, true, false), LATE(9, 12, true, true, false), LIFTS(5, 12, false, true, false), PAD(5, 4, true, true, true),
        HOLDS_THE_KEY(0, 0, true, false, false), LETS_GO(0, 999, false, true, false);

        final int delay;
        final double over;
        final boolean gas, catches, analog;

        Driver(int delay, double over, boolean gas, boolean catches, boolean analog) {
            this.delay = delay;
            this.over = over;
            this.gas = gas;
            this.catches = catches;
            this.analog = analog;
        }
    }

    /**
     * {@code turned}: degrees of heading when it goes straight again (or after 4 s); {@code widest} slide; speed kept; seconds;
     * {@code across}: how fast it still was when the slide passed 90 degrees (0: it never did); {@code stopped}: under 1 block a second at
     * most half a second after that.
     */
    record Turn(double turned, double widest, double kept, double time, boolean settled, double across, boolean stopped) {
        boolean spun() { return widest > 90; }

        /** Not a spin: braked nearly to a standstill, it only came past 90 degrees slower than {@code slow}, and stopped there. */
        boolean stood(double slow) { return spun() && across < slow && stopped; }
    }

    private HandbrakeTurn() {
    }

    /** The angle between the nose and the way the car goes, degrees, positive in a right-hand slide. */
    static double slide(CarState s) {
        Vec3 v = s.velocity(), f = s.rotation().rotate(Vec3.FORWARD), l = s.rotation().rotate(Vec3.LEFT);
        if (v.x * v.x + v.z * v.z < 1) return 0;
        return Math.toDegrees(Math.atan2(v.x * l.x + v.z * l.z, v.x * f.x + v.z * f.z));
    }

    /** The car driving straight at {@code from} blocks a second. */
    static CarState at(CarSpec spec, World road, double from) {
        Rig r = new Rig(spec, road, new Vec3(0.5, 0, 0.5), 0);
        r.s.occupied = true;
        r.until(1600, t -> CarInput.of(r.s.speed() < from ? 1 : 0, 0, 0, false), s -> s.speed() >= from - 0.3);
        return r.s;
    }

    private static double yaw(CarState s) {
        Vec3 f = s.rotation().rotate(Vec3.FORWARD);
        return Math.toDegrees(Math.atan2(M.neg(f.x), f.z));
    }

    static Turn go(CarSpec spec, World road, CarState start, int pull, boolean hand, Driver d) {
        CarState s = start.copy();
        CarSim sim = new CarSim(spec, Surfaces.standard());
        double v0 = s.speed(), yaw = yaw(s), turned = 0, widest = 0, stick = 1, across = 0;
        double[] seen = new double[64];
        int t = 0, past = -1;
        boolean settled = false, stopped = false;
        for (; t < 80 && !settled; t++) {
            double a = t >= d.delay ? seen[(t - d.delay) % 64] : 0, key = 0;
            if (t < pull || !d.catches && t < 40) key = 1;
            else if (d.analog) key = Math.abs(a) < d.over ? 0 : Math.max(-1, Math.min(1, M.neg(a) / 30));
            else if (d.catches) key = a > d.over ? -1 : a < M.neg(d.over) ? 1 : 0;
            stick += Math.max(-0.35, Math.min(0.35, key - stick));
            sim.tick(s, CarInput.of(t < pull || d.gas ? 1 : 0, 0, d.analog ? stick : key, hand && t < pull), road);
            double y = yaw(s), by = y - yaw;
            if (by > 180) by -= 360;
            if (by < -180) by += 360;
            yaw = y;
            turned += by;
            double now = slide(s);
            seen[t % 64] = now;
            widest = Math.max(widest, Math.abs(now));
            if (past < 0 && widest > 90) {
                past = t;
                across = s.speed();
            }
            stopped |= past >= 0 && t <= past + 10 && s.speed() < 1;
            settled = t > pull + 4 && Math.abs(now) < 5 && Math.abs(s.wy) < 0.4;
        }
        return new Turn(Math.abs(turned), widest, s.speed() / v0, t / 20.0, settled, across, stopped);
    }
}
