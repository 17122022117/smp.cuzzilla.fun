package fun.cuzzilla.smp.cars.net;

/**
 * Works the error of a guessed picture off ({@link RunOn}): what is drawn is the guess plus an offset, and every piece of
 * news changes the guess and puts the difference into the offset, so nothing jumps. The offset goes to nothing like a
 * critically damped spring. {@link Blend}'s ease of fixed length won't do here: news comes 20 times a second, and an ease
 * begun anew each time never gets anywhere (the offset of a stall grew from 5 to 13 blocks). A spring takes any number
 * of pushes. A big offset is worked off at no more than {@code most} blocks a second.
 */
final class Settle {
    /** 1/s: how stiff for a small error. */
    static final double STIFF = 6;
    /** m/s²: the hardest it brakes or pushes what is drawn. */
    static final double HARDEST = 90, SOFT = 36, GENTLE = 25;
    double x, y, z, vx, vy, vz, rx, ry, rz, wx, wy, wz;
    private final double[] t = new double[4], u = new double[4];

    void clear() {
        x = y = z = vx = vy = vz = rx = ry = rz = wx = wy = wz = 0;
    }

    double size() {
        return M.len(x, y, z);
    }

    /** The guess went from {@code a} to {@code b} (same instant); what is drawn stays. */
    void moved(CarView a, CarView b) {
        x += a.px - b.px;
        y += a.py - b.py;
        z += a.pz - b.pz;
        double dvx = a.vx - b.vx, dvz = a.vz - b.vz, go = Math.sqrt(b.vx * b.vx + b.vz * b.vz);
        if (go > 5) {
            double ux = b.vx / go, uz = b.vz / go, l = dvx * ux + dvz * uz, c = (dvx * uz - dvz * ux) * (1 - (1 - KICK_SIDE) * M.clamp((go - 12) / 10, 0, 1));
            dvx = l * ux + c * uz;
            dvz = l * uz - c * ux;
        }
        vx += dvx;
        vy += a.vy - b.vy;
        vz += dvz;
        M.fromRotVec(rx, ry, rz, t);
        M.mul(t[0], t[1], t[2], t[3], a.qx, a.qy, a.qz, a.qw, u);
        M.mul(u[0], u[1], u[2], u[3], M.neg(b.qx), M.neg(b.qy), M.neg(b.qz), b.qw, t);
        M.normalize(t);
        M.toRotVec(t[0], t[1], t[2], t[3], u);
        rx = u[0];
        ry = u[1];
        rz = u[2];
        wx += a.wx - b.wx;
        wy += a.wy - b.wy;
        wz += a.wz - b.wz;
    }

    /** 1/s, m/s: across the way the car goes an error is worked off this fast: nobody takes that for a boost. */
    private static final double SIDE = 4, SIDE_MOST = 4;
    /**
     * How much of a change of the guess's sideways speed the picture carries on with, at racing speed (below 12 m/s all of
     * it, where cars lean on each other). In a bend every piece of news turns the guess a little further; a picture that
     * went on in the old direction each time was drawn twice as far to the side as the guess itself was wrong.
     */
    private static final double KICK_SIDE = 0.25;

    void advance(double dt, double most, double hardest) {
        advance(dt, most, hardest, 0, 0);
    }

    /** {@code dx}, {@code dz}: the way the car goes (unit; 0, 0 = it stands). Across it an error may go faster: nobody takes that for a boost. */
    void advance(double dt, double most, double hardest, double dx, double dz) {
        if (dt <= 0) {
            return;
        }
        // The offset is drawn home at a speed that grows with it, up to most; its own speed comes to that one stiffly,
        // however big the offset (a spring made softer instead let the kicks of the news add up: 3 blocks became 25).
        int n = Math.min(12, (int) Math.ceil(dt * 60 - 1e-6));
        double h = dt / n, keep = Math.exp(M.neg(2 * STIFF) * h);
        for (int i = 0; i < n; i++) {
            double r = Math.min(STIFF / 2, most / Math.max(1e-6, size()));
            double ux = M.neg(x) * r, uy = M.neg(y) * r, uz = M.neg(z) * r;
            if (dx != 0 || dz != 0) {
                double side = x * dz - z * dx, more = side * Math.max(0, Math.min(SIDE, Math.max(SIDE_MOST, most) / Math.max(1e-6, Math.abs(side))) - r);
                ux -= dz * more;
                uz += dx * more;
            }
            double ax = (ux - vx) * (1 - keep), ay = (uy - vy) * (1 - keep), az = (uz - vz) * (1 - keep);
            // (as hard as the news is big: a car that pulled away 0.2 s ago is not there in three frames)
            double most1 = Math.min(hardest, Math.max(SOFT, 6 * M.len(vx, vy, vz)));
            double hard = most1 * h / Math.max(1e-9, M.len(ax, ay, az));
            if (hard < 1) {                              // (he had stopped long ago: a firm stop, not a dead one)
                ax *= hard;
                ay *= hard;
                az *= hard;
            }
            double nx = vx + ax, ny = vy + ay, nz = vz + az;
            x += (vx + nx) / 2 * h;
            y += (vy + ny) / 2 * h;
            z += (vz + nz) / 2 * h;
            vx = nx;
            vy = ny;
            vz = nz;
        }
        double g = Math.exp(M.neg(STIFF) * dt);
        double a = wx + STIFF * rx, b = wy + STIFF * ry, c = wz + STIFF * rz;
        rx = (rx + a * dt) * g;
        ry = (ry + b * dt) * g;
        rz = (rz + c * dt) * g;
        wx = a * g - STIFF * rx;
        wy = b * g - STIFF * ry;
        wz = c * g - STIFF * rz;
    }

    void apply(CarView p) {
        p.px += x;
        p.py += y;
        p.pz += z;
        p.vx += vx;
        p.vy += vy;
        p.vz += vz;
        M.fromRotVec(rx, ry, rz, t);
        M.mul(t[0], t[1], t[2], t[3], p.qx, p.qy, p.qz, p.qw, u);
        M.normalize(u);
        p.qx = u[0];
        p.qy = u[1];
        p.qz = u[2];
        p.qw = u[3];
    }
}
