package fun.cuzzilla.smp.cars.net;

/**
 * Where a car someone else drives is by now, reckoned from its last snapshots (docs/CARS-PLAN.md § Netcode, "The others
 * in the present"). News of it is a trip or two old, at a ping of 300 up to 0.4 s: 14 blocks at racing speed. It is
 * carried on along the way it was turning and speeding up over its last moments, on the ground, and never into a block.
 *
 * The averages matter more than the physics: a driver on keys has the key up again a tenth of a second later, and the
 * real simulation with the last input held was further off (0.5 s ahead, worst twentieth: 1.9 to 2.1 blocks against 1.0
 * to 1.4) and costs a car's whole step sixty times a snapshot. The way is worked out once a snapshot, in knots 1/20 s
 * apart; a frame only reads between two of them.
 */
final class RunOn {
    static final double H = 0.05;
    private static final int KNOTS = 64;
    /** The turn and the pull of the last 0.15 s give way to the longer mean (the turn) and to nothing (the pull). */
    static final double SHORT = 0.15, LONG = 0.6, TURN_FADE = 0.35, PULL_FADE = 0.45, BRAKE_FADE = 0.2;
    private static final double GRAVITY = 16;

    private final double[] x = new double[KNOTS], y = new double[KNOTS], z = new double[KNOTS], vx = new double[KNOTS],
            vy = new double[KNOTS], vz = new double[KNOTS], turned = new double[KNOTS];
    private int n;
    private final CarView from = new CarView();
    private int knotAt;
    private double heading, speed, turn, turnLong, spin, pull, clear;
    private boolean ground, reverse;
    private CarSpec spec;
    private RemoteCar.Way way;
    // the way someone took here before (Trails): where on it the guess is, and how the car compares with that one
    private Trails trails;
    private Trails.Way old;
    private int oldAt;
    private double oldOn, faster, askew, searched = -1e9;
    /** What the car itself was doing gives way to what was done here before with this time constant. */
    static final double OWN = 0.2, OWN_SPEED = 0.4,
            OTHERS = 0.4;    // (share of the change of speed taken from another car's way)

    private int car;
    /** The server stops this car (its driver fell silent) from this long after the snapshot on, this hard (NaN: it does not). */
    private double stopAt = Double.NaN, stopBy;

    /** To be said after {@link #begin}. */
    void stops(double at, double by) {
        stopAt = at;
        stopBy = by;
    }

    void trails(Trails t, int car) {
        this.car = car;
        trails = t;
    }
    private final double[] q = new double[4], t = new double[4];

    /** {@code turn}, {@code turnLong}: rad/s of its way; {@code spin}: of its body; {@code pull}: m/s² along its way;
     *  {@code real}: how much of its speed it really makes (less than 1: it pushes against something). */
    void begin(CarView s, CarSpec spec, RemoteCar.Way way, double turn, double turnLong, double spin, double pull, double real) {
        from.set(s);
        from.vx *= real;
        from.vy *= real;
        from.vz *= real;
        s = from;
        this.spec = spec;
        this.way = way;
        this.turn = turn;
        this.turnLong = turnLong;
        this.spin = spin;
        this.pull = pull;
        stopAt = Double.NaN;
        speed = Math.sqrt(s.vx * s.vx + s.vz * s.vz);
        heading = Math.atan2(s.vx, s.vz);
        clear = way == null ? Double.NaN : below(s.px, s.py, s.pz, Math.sin(heading), Math.cos(heading));
        ground = clear < spec.hy + 1.2;                  // (its middle this far over the ground: on its wheels)
        x[0] = s.px;
        y[0] = s.py;
        z[0] = s.pz;
        vx[0] = s.vx;
        vy[0] = s.vy;
        vz[0] = s.vz;
        turned[0] = 0;
        n = 1;
        double ux = Math.sin(heading), uz = Math.cos(heading), t = s.seq * Net.STEP;
        boolean all = Math.abs(t - searched) > 0.5;      // (all of them, a few thousand points: twice a second at most)
        if (trails == null || speed < 5 || !trails.find(s.px, s.py, s.pz, ux, uz, 0.8 * speed, old, oldAt, all, car)) {
            old = null;
        } else {
            old = trails.way;
            oldAt = trails.at;
            int i = oldAt % old.x.length;
            oldOn = M.clamp((s.px - old.x[i]) * old.ux[i] + (s.pz - old.z[i]) * old.uz[i], 0, Trails.STEP);
            faster = M.clamp(speed / Math.max(3, old.v[i]), 0.5, 1.6);
            askew = Math.asin(M.clamp(old.uz[i] * ux - old.ux[i] * uz, -1, 1));
        }
        if (all) {
            searched = t;
        }
        knotAt = oldAt;
    }

    /** How far the ground is under the car, the mean over its length: a step in the road is a ramp to a car. */
    private double below(double px, double py, double pz, double ux, double uz) {
        double sum = 0;
        for (int i = -1; i <= 1; i++) {
            double o = i * spec.hz * 0.8;
            sum += way.free(px + ux * o, py + 1, pz + uz * o, 0, -1, 0, 5) - 1;
        }
        return sum / 3;
    }

    private void knot() {
        int i = n - 1;
        double at = (i + 0.5) * H, k = Math.exp(M.neg(at) / TURN_FADE);
        double w = turnLong + (turn - turnLong) * k;
        double before = speed, p = pull * Math.exp(M.neg(at) / (pull < 0 ? BRAKE_FADE : PULL_FADE));
        if (old != null) {
            // as far along the old way as the car gets in this knot: its turn and its change of speed there are the guess
            int to = knotAt, len = old.x.length;
            double on = oldOn + speed * H;
            while (on >= Trails.STEP && to + 1 < old.n && !old.cut[(to + 1) % len]) {
                double gx = old.x[(to + 1) % len] - old.x[to % len], gz = old.z[(to + 1) % len] - old.z[to % len];
                on -= Math.max(0.5, Math.sqrt(gx * gx + gz * gz));
                to++;
            }
            int a = Math.max(knotAt - 1, Math.max(0, old.n - len + 1)), b = Math.min(to + 2, old.n - 1);
            double span = 0;
            for (int j = a; j < b; j++) {
                if (old.cut[(j + 1) % len]) {
                    span = 0;
                    break;
                }
                double gx = old.x[(j + 1) % len] - old.x[j % len], gz = old.z[(j + 1) % len] - old.z[j % len];
                span += Math.sqrt(gx * gx + gz * gz);
            }
            if (to + 1 >= old.n || span < 1) {
                old = null;                              // (it ends here)
            } else {
                int i0 = a % len, i1 = b % len;
                double bend = Math.asin(M.clamp(old.uz[i0] * old.ux[i1] - old.ux[i0] * old.uz[i1], -1, 1)) / span;
                double gain = (old.v[i1] * old.v[i1] - old.v[i0] * old.v[i0]) / (2 * span) * faster * faster;
                double own = Math.exp(M.neg(at) / OWN), ownSpeed = Math.exp(M.neg(at) / OWN_SPEED);
                if (old.car != car) {
                    gain *= OTHERS;                      // (everybody takes the same bend, but not at the same speed)
                }
                w = turn * own + (bend * speed - askew * 0.8) * (1 - own);
                askew += (w - bend * speed) * H;
                p = p * ownSpeed + M.clamp(gain, M.neg(spec.maxAccel), spec.maxAccel) * (1 - ownSpeed);
                knotAt = to;
                oldOn = M.clamp(on, 0, Trails.STEP);
            }
        }
        double braked = M.nan(stopAt) ? 0 : M.clamp((i + 1) * H - stopAt, 0, H);
        if (braked > 0) {                                // (for the part of this knot after it began)
            p = p * (1 - braked / H) - stopBy * braked / H;
        }
        speed = M.clamp(speed + p * H, 0, Math.max(speed, spec.maxSpeed));
        if (speed < 0.3 && (pull < 0 || braked > 0)) {
            speed = 0;
        }
        double mid = heading + w * H / 2, v = (before + speed) / 2;
        heading += w * H;
        double ux = Math.sin(mid), uz = Math.cos(mid), go = v * H;
        double nx = x[i], nz = z[i];
        if (way != null && go > 1e-4) {
            double nose = spec.hz + Math.abs(spec.cz);
            double free = way.free(x[i], y[i] + RemoteCar.SHOULDER, z[i], ux, 0, uz, go + nose);
            if (free < go + nose - 1e-6) {
                // Something stands in the way. Blocks are square to the axes: along a wall it slides on, against one it stops.
                double ax = Math.abs(ux), az = Math.abs(uz);
                boolean xFree = ax > 0.05 && way.free(x[i], y[i] + RemoteCar.SHOULDER, z[i], ux / ax, 0, 0, ax * go + nose) >= ax * go + nose - 1e-6;
                boolean zFree = az > 0.05 && way.free(x[i], y[i] + RemoteCar.SHOULDER, z[i], 0, 0, uz / az, az * go + nose) >= az * go + nose - 1e-6;
                double k0 = M.clamp((free - nose) / go, 0, 1);
                if (xFree == zFree) {
                    nx += ux * go * k0;
                    nz += uz * go * k0;
                    speed = 0;
                } else {
                    nx += ux * go * (xFree ? 1 : k0);
                    nz += uz * go * (zFree ? 1 : k0);
                    double along = xFree ? ux : uz;
                    speed *= Math.abs(along);
                    heading = xFree ? (ux > 0 ? Math.PI / 2 : M.neg(Math.PI / 2)) : (uz > 0 ? 0 : Math.PI);
                }
                turn = turnLong = pull = 0;
                old = null;
            } else {
                nx += ux * go;
                nz += uz * go;
            }
        } else {
            nx += ux * go;
            nz += uz * go;
        }
        double ny = y[i] + vy[i] * H, nvy = vy[i] - GRAVITY * H;
        if (way == null) {
            ny = y[i] + vy[0] * H * k;
            nvy = vy[0] * k;
        } else {
            double under = below(nx, y[i], nz, ux, uz), rest = Math.min(clear, spec.hy + 1.2);
            double floor = y[i] - under + rest;          // the height it has when it stands there as it stood before
            if (ground && under < 3 || ny < floor) {
                nvy = (floor - y[i]) / H;
                ny = floor;
                ground = true;
            }
        }
        x[n] = nx;
        y[n] = ny;
        z[n] = nz;
        double hs = Math.sin(heading), hc = Math.cos(heading);
        vx[n] = hs * speed;
        vy[n] = nvy;
        vz[n] = hc * speed;
        turned[n] = turned[i] + (w + (spin - turn) * k) * H;
        n++;
    }

    /** The car {@code over} seconds after the snapshot it began from. */
    void at(double over, CarView out) {
        out.set(from);
        int i = Math.min(KNOTS - 2, (int) (over / H));
        while (n < i + 2) {
            knot();
        }
        double s = Math.min(1, over / H - i), s2 = s * s, s3 = s2 * s;
        double h00 = 2 * s3 - 3 * s2 + 1, h10 = (s3 - 2 * s2 + s) * H, h01 = 3 * s2 - 2 * s3, h11 = (s3 - s2) * H;
        double d00 = (6 * s2 - 6 * s) / H, d10 = 3 * s2 - 4 * s + 1, d11 = 3 * s2 - 2 * s;
        int j = i + 1;
        out.px = h00 * x[i] + h10 * vx[i] + h01 * x[j] + h11 * vx[j];
        out.pz = h00 * z[i] + h10 * vz[i] + h01 * z[j] + h11 * vz[j];
        out.py = y[i] + (y[j] - y[i]) * s;
        out.vx = d00 * (x[i] - x[j]) + d10 * vx[i] + d11 * vx[j];
        out.vz = d00 * (z[i] - z[j]) + d10 * vz[i] + d11 * vz[j];
        out.vy = (y[j] - y[i]) / H;
        double yaw = turned[i] + (turned[j] - turned[i]) * s;
        M.fromRotVec(0, yaw, 0, q);
        M.mul(q[0], q[1], q[2], q[3], from.qx, from.qy, from.qz, from.qw, t);
        M.normalize(t);
        out.qx = t[0];
        out.qy = t[1];
        out.qz = t[2];
        out.qw = t[3];
        out.wx = 0;
        out.wy = (turned[j] - turned[i]) / H;
        out.wz = 0;
    }
}
