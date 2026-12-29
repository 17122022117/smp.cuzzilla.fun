package fun.cuzzilla.smp.cars.physics;

/**
 * One bend of a drift map, driven sideways by a {@link DriftDriver.Kind}: a straight, an arc of {@code radius} over
 * {@code degrees}, a straight, all {@code width} wide (no blocks: only where the car is counts). The driver aims for the
 * middle by the angle alone: it looks where its present curve will take it, wants more angle when that is wide, less when
 * it cuts in (far inside it lets the slide go), and lifts when more angle isn't enough. All of it seen as late as that kind of driver sees.
 */
final class DriftBend {
    /** off: the car's centre at its worst, blocks from the road's middle; sideways: the share of the arc at 15 degrees or more. */
    record Run(double off, double sideways, double angle, double in, double out, boolean spun) {}

    static boolean trace;
    /** Seconds of the angle's movement the driver allows for (0: steers by the angle it saw alone, as every bar for the first handling was taken). */
    static double look;

    static Run drive(CarSpec spec, DriftDriver.Kind k, double radius, double degrees, double speed, long seed) {
        Rig r = new Rig(spec, new GridWorld(Surfaces.ROAD), new Vec3(0, 0, 0), 0);
        r.s.occupied = true;
        java.util.Random rnd = new java.util.Random(seed);
        r.until(1600, t -> TerrainTest.hold(r, speed), s -> s.speed() >= speed - 0.3);
        // the arc starts 0.35 s ahead (a human starts the slide before the bend) and turns right (toward -x)
        double z0 = r.s.pz + speed * 0.35, cx = r.s.px - radius, arc = Math.toRadians(degrees);
        double[] seenA = new double[32];
        double[][] seen = new double[32][];
        double off = 0, sum = 0, in = r.s.speed(), stick = 1;
        int n = 0, side = 0, key = 1, since = 9;
        boolean spun = false;
        for (int t = 0; t < 400; t++) {
            // where along the arc (radians) and how far outside the middle
            double x = r.s.px - cx, z = r.s.pz - z0, done = z < 0 && x > 0 ? 0 : Math.atan2(z, x);
            if (done < -0.5) done += 2 * Math.PI;
            double e = z < 0 && x > 0 ? x - radius : done >= arc ? 0 : Math.hypot(x, z) - radius;
            int now = t % 32, then = Math.max(0, t - k.delay()) % 32, before = Math.max(0, t - k.delay() - 4) % 32;
            seen[now] = new double[]{r.s.px, r.s.pz, r.s.vx, r.s.vz};
            seenA[now] = DriftDriver.slide(r.s);
            if (done >= arc) break;
            if (done > 0) {
                off = Math.max(off, Math.abs(e));
                n++;
                if (seenA[now] >= 15) side++;
                sum += seenA[now];
            }
            if (Math.abs(seenA[now]) > 100) spun = true;
            // where it will be a moment on if it goes on curving as it did (as seen: late), against the road there
            double on = k.delay() / 20.0 + 0.45, dt = Math.max(1, Math.min(t - k.delay(), 4)) / 20.0;
            double[] p = seen[then], q = seen[before];
            double ax = (p[2] - q[2]) / dt, az = (p[3] - q[3]) / dt;
            double fx = p[0] + p[2] * on + ax * on * on / 2 - cx, fz = p[1] + p[3] * on + az * on * on / 2 - z0;
            double fd = Math.atan2(fz, fx);
            if (fd < -0.5) fd += 2 * Math.PI;
            double ahead = fz < 0 && fx > 0 ? fx - radius : fd >= arc ? (degrees > 170 ? M.neg(fx) - radius : 0) : Math.hypot(fx, fz) - radius;
            double aim = Math.max(ahead < -5 ? 0 : 18, Math.min(50, 28 + 4 * ahead)), a = seenA[then] + (seenA[then] - seenA[Math.max(0, t - k.delay() - 2) % 32]) * 10 * look;
            int want = a < aim - 6 ? 1 : a > aim + 6 ? -1 : 0;
            if (t >= 8 && k.slip() > 0 && rnd.nextDouble() < k.slip()) want = rnd.nextInt(3) - 1;
            since++;
            if (t < 8) key = 1;
            else if (want != key && since >= k.keep()) { key = want; since = 0; }
            if (k.analog() && t >= 8) {                 // a thumb: as far as the angle is off, and it takes a moment
                double to = k.slip() > 0 && rnd.nextDouble() < k.slip() ? rnd.nextDouble() * 2 - 1 : Math.max(-1, Math.min(1, (aim - a) / 25));
                stick += Math.max(-0.35, Math.min(0.35, to - stick));
            }
            double steer = k.analog() ? Math.signum(stick) * Math.pow(Math.abs(stick), 1.6) : key;
            boolean lift = t >= 8 && ahead > 3 && r.s.speed() > 8;
            if (trace) System.out.printf("%4.2f arc %4.0f off %+5.1f ahead %+5.1f aim %3.0f angle %+4.0f v %4.1f steer %+.1f %s%n", t / 20.0,
                    Math.toDegrees(done), e, ahead, aim, seenA[now], r.s.speed(), steer, lift ? "" : "W");
            r.run(1, CarInput.of(lift ? 0 : 1, 0, steer, t < 7));
        }
        return new Run(off, n > 0 ? (double) side / n : 0, n > 0 ? sum / n : 0, in, r.s.speed(), spun);
    }
}
