package fun.cuzzilla.smp.cars.physics;

/**
 * Car against car: one contact solve for two cars that touch, for a crash and for one car steadily shoving another.
 * Call it once per substep after both cars have stepped ({@link #tick} does that for a whole tick), with the pair always
 * in the same order (the lower car id first): client and server then get the same bits.
 *
 * <p>Each car is oriented boxes: its hull and its cabin (unions of the spec's body boxes) and one per tyre (touching
 * along its hub line). Every corner of one box
 * inside the other is a contact point; the points are solved together (sequential impulses, accumulated and clamped, with
 * friction), so a bumper pressed flat against another carries a steady force instead of a row of hits. Slow contacts
 * don't bounce. Swept: detection looks as far ahead as the pair can close in the next substep, and a point still apart
 * may close by its gap and no more (a speculative contact), so no closing speed tunnels or sinks in. The overlap left
 * over is taken out half per step, positions only, so it never adds speed.
 *
 * <p>Same rules as {@link CarSim}: + − × ÷ and sqrt only, a fixed order, no allocation-dependent state. One instance per
 * pair of specs and thread. A push group solves the same pair many times a step while neither car moves, only their
 * speeds change ({@code Push.JOINT} rounds): what follows from the two poses alone (box axes, separations, corners,
 * effective masses) is kept until a pose changes. That is the only thing kept, and it can't be seen in a result: every
 * call gives the bits it would give a new instance ({@code PileBitsTest}).
 */
public final class CarPair {
    private static final double SLOP = 0.01, BOUNCE_SPEED = 1.5;
    /** The share of the leftover overlap taken out per step (positions only). */
    private static final double FIX = 0.5;
    private static final int ROUNDS = 10, MAX_POINTS = 64;

    private final CarSpec sa, sb;
    private final Vec3[] centreA, centreB;
    private final double[][] halfA, halfB;
    private final double radiusA, radiusB;
    private final Terrain.Contact hit = new Terrain.Contact();

    // ---- the contact points of this solve: normal (from B to A), arms from the two centres, gap, solved impulses
    private int count;
    private final double[] nx = new double[MAX_POINTS], ny = new double[MAX_POINTS], nz = new double[MAX_POINTS];
    private final double[] rax = new double[MAX_POINTS], ray = new double[MAX_POINTS], raz = new double[MAX_POINTS];
    private final double[] rbx = new double[MAX_POINTS], rby = new double[MAX_POINTS], rbz = new double[MAX_POINTS];
    private final double[] target = new double[MAX_POINTS], jn = new double[MAX_POINTS], gap = new double[MAX_POINTS];
    private final double[] jtx = new double[MAX_POINTS], jty = new double[MAX_POINTS], jtz = new double[MAX_POINTS];
    /** Where a point's normal effective mass is kept in {@link #massOf} (its normal follows from the poses), or -1. */
    private final int[] source = new int[MAX_POINTS];
    private double margin;
    /** The two cars' speeds while they are solved. */
    private double vax, vay, vaz, wax, way, waz, vbx, vby, vbz, wbx, wby, wbz;
    private double iax, iay, iaz, ibx, iby, ibz, invA, invB;
    /** A small result of the helpers (a vector without an allocation). */
    private double ox, oy, oz;

    // ---- what follows from the two poses alone, kept while they stay the same to the bit
    private boolean posed;
    private long kax, kay, kaz, kaqw, kaqx, kaqy, kaqz, kbx, kby, kbz, kbqw, kbqx, kbqy, kbqz;
    private double pax, pay, paz, pbx, pby, pbz, dx, dy, dz;
    private double qaw, qax, qay, qaz, qbw, qbx, qby, qbz;
    private Vec3[] ua, ub;
    private final Vec3[] boxA, boxB;
    /** The eight corners of each hull and cabin (x, y, z each), null for a box the car doesn't have. */
    private final double[][] cornerA = new double[2][], cornerB = new double[2][];
    private final Body[] bodies = new Body[4];
    private final Tyre[] tyres;
    /** Points per body pair: A's corners, B's corners, the one of edge across edge. */
    private static final int PER_BODY = 17;
    /** 1 / effective mass along the normal per {@link #source}, 0 = not worked out for these poses yet. */
    private final double[] massOf;

    /** Hull or cabin of A against hull or cabin of B. */
    private static final class Body {
        int i, j;
        /** Separating axes worked out so far, 11 numbers each: the axis, A's and B's three reaches along it, distance, weight (0 = none). */
        int axes;
        final double[] axis = new double[15 * 11];
        /** The axis that last told them apart (asked first), or -1. */
        int apart;
        /** The real boxes: not asked yet, overlapping, apart. */
        int real;
        double depth, nx, ny, nz, planeA, planeB;
        boolean corners, edge;
        /** How far each corner of one box is from the other's centre along that one's axes. */
        final double[] inB = new double[24], inA = new double[24];
        double edgeX, edgeY, edgeZ;
    }

    private static final int UNASKED = 0, OVERLAP = 1, APART = 2;

    /** A tyre of one car against a box or tyre of the other. */
    private static final class Tyre {
        int i, j;
        /** Separating axes looked at so far (8 = all, then gap and normal are final; before, gap is at most the final one). */
        int axes;
        double gap, nx, ny, nz, atX, atY, atZ;
        boolean inHull;
    }

    /** Results of the last {@link #solve}: closing speed at the contact before it (m/s), the impulse on A (N·s, world). */
    public double closing, impulseX, impulseY, impulseZ;
    /** Take the leftover overlap out of the positions in this solve (off for all but the last of several rounds). */
    public boolean fixPositions = true;
    /** Solve the speeds (off: a pass that only takes the overlap out of the positions). */
    public boolean velocities = true;
    /** A car held where it is (pressed against terrain): the other takes the whole push-out. */
    public boolean pinA, pinB;
    /** How deep the two overlapped (blocks), 0 = apart. */
    public double overlap;
    /** Contact point (world). */
    public double pointX, pointY, pointZ;

    public CarPair(CarSpec a, CarSpec b) {
        sa = a;
        sb = b;
        centreA = new Vec3[2 + a.wheels.length]; halfA = new double[2 + a.wheels.length][];
        centreB = new Vec3[2 + b.wheels.length]; halfB = new double[2 + b.wheels.length][];
        radiusA = boxes(a, centreA, halfA);
        radiusB = boxes(b, centreB, halfB);
        boxA = new Vec3[centreA.length];
        boxB = new Vec3[centreB.length];
        for (int g = 0; g < 2; g++) {
            if (centreA[g] != null) cornerA[g] = new double[24];
            if (centreB[g] != null) cornerB[g] = new double[24];
        }
        tyres = new Tyre[centreA.length * centreB.length - 4];
        massOf = new double[4 * PER_BODY + tyres.length];
        int t = 0;
        for (int i = 0; i < centreA.length; i++) for (int j = 0; j < centreB.length; j++) {
            if (i < 2 && j < 2) {
                Body p = bodies[2 * i + j] = new Body();
                p.i = i;
                p.j = j;
            } else {
                Tyre p = tyres[t++] = new Tyre();
                p.i = i;
                p.j = j;
            }
        }
    }

    /**
     * The hull (every body box below the roof), the cabin (the boxes that reach it) and a box per tyre (its width, its
     * diameter tall and long, centred on the hub at the static ride height); returns the bounding radius.
     */
    private static double boxes(CarSpec s, Vec3[] centre, double[][] half) {
        double roof = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < s.body.length; i += 6) roof = Math.max(roof, s.body[i + 4]);
        double radius = 0;
        for (int g = 0; g < 2; g++) {
            double x0 = 1e9, y0 = 1e9, z0 = 1e9, x1 = -1e9, y1 = -1e9, z1 = -1e9;
            for (int i = 0; i < s.body.length; i += 6) {
                boolean cabin = s.body[i + 4] >= roof - 1e-9;
                if (cabin != (g == 1)) continue;
                x0 = Math.min(x0, s.body[i]); y0 = Math.min(y0, s.body[i + 1]); z0 = Math.min(z0, s.body[i + 2]);
                x1 = Math.max(x1, s.body[i + 3]); y1 = Math.max(y1, s.body[i + 4]); z1 = Math.max(z1, s.body[i + 5]);
            }
            // the hull reaches down to the axles too (bumpers and sills are low: a low car doesn't slide under a truck),
            // and runs the body's whole length (a chassis and rear underride bar under a box body that is all cabin)
            if (g == 0) {
                for (CarSpec.Wheel w : s.wheels)
                    y0 = Math.min(y0, w.y - w.restLength + s.mass * s.gravity / s.wheels.length / w.spring);
                for (int i = 0; i < s.body.length; i += 6) {
                    z0 = Math.min(z0, s.body[i + 2]);
                    z1 = Math.max(z1, s.body[i + 5]);
                }
            }
            if (x0 > x1) continue;                               // a one-box body has no separate hull
            centre[g] = new Vec3((x0 + x1) / 2, (y0 + y1) / 2, (z0 + z1) / 2);
            half[g] = new double[]{(x1 - x0) / 2, (y1 - y0) / 2, (z1 - z0) / 2};
            radius = Math.max(radius, centre[g].length() + new Vec3(half[g][0], half[g][1], half[g][2]).length());
        }
        for (int i = 0; i < s.wheels.length; i++) {
            CarSpec.Wheel w = s.wheels[i];
            double hub = w.y - w.restLength + s.mass * s.gravity / s.wheels.length / w.spring;
            centre[2 + i] = new Vec3(w.x, hub, w.z);
            half[2 + i] = new double[]{Math.max(0.1, 0.2 * w.radius * w.tyres), w.radius, w.radius};
            radius = Math.max(radius, centre[2 + i].length() + 1.5 * w.radius);
        }
        return radius;
    }

    /** One game tick of two cars that may touch: 6 × (A's step, B's step, the contact). */
    public void tick(CarSim simA, CarState a, CarInput ia, CarSim simB, CarState b, CarInput ib, World world) {
        for (int k = 0; k < CarSim.SUBSTEPS; k++) {
            simA.substep(a, ia, world);
            simB.substep(b, ib, world);
            solve(a, b);
        }
    }

    /** Could they touch within a tick? The cheap test for the caller's broad phase. */
    public boolean near(CarState a, CarState b) {
        double r = radiusA + radiusB + 0.5 + (a.speed() + b.speed()) * CarSim.TICK;
        return a.position().sub(b.position()).dot(a.position().sub(b.position())) < r * r;
    }

    /** Solves the contact between the two cars, if any; true if they pushed each other. Wakes a sleeping car it hits. */
    public boolean solve(CarState a, CarState b) {
        closing = overlap = impulseX = impulseY = impulseZ = 0;
        double ex = a.px - b.px, ey = a.py - b.py, ez = a.pz - b.pz;
        if (ex * ex + ey * ey + ez * ez > (radiusA + radiusB) * (radiusA + radiusB)) return false;
        pose(a, b);
        count = 0;
        // swept: how far the two can close within the next substep (relative speed of the centres plus what spinning
        // adds at the hull's reach). Detection looks that far ahead; a point still apart is a speculative contact
        // that may close at most its gap per step, so no speed tunnels or sinks in, with nothing kept between calls
        vax = a.vx; vay = a.vy; vaz = a.vz; wax = a.wx; way = a.wy; waz = a.wz;
        vbx = b.vx; vby = b.vy; vbz = b.vz; wbx = b.wx; wby = b.wy; wbz = b.wz;
        double cx = vax - vbx, cy = vay - vby, cz = vaz - vbz;
        margin = (Math.sqrt(cx * cx + cy * cy + cz * cz) + Math.sqrt(wax * wax + way * way + waz * waz) * radiusA
                + Math.sqrt(wbx * wbx + wby * wby + wbz * wbz) * radiusB) * CarSim.DT + 0.01;
        double depth = 0, outX = 0, outY = 1, outZ = 0;
        for (int i = 0, t = 0; i < centreA.length; i++) for (int j = 0; j < centreB.length; j++) {
            boolean body = i < 2 && j < 2;
            int tyre = body ? -1 : t++;
            if (centreA[i] == null || centreB[j] == null) continue;
            if (!body) {
                // a tyre is a cylinder across its car (flat sides): it meets the other box at the box's point nearest its
                // axle, pushed out through the nearer of tread and side; only where the tyre stands proud of its body or
                // something is under the hubs (a box inside the body's sides at hub height came through the hull)
                Tyre p = tyres[tyre];
                if (count == MAX_POINTS || !meets(p)) continue;
                point(p.atX, p.atY, p.atZ, p.nx, p.ny, p.nz, p.gap, 4 * PER_BODY + tyre);
                double dd = M.neg(p.gap);
                if (dd > depth) {
                    depth = dd;
                    outX = p.nx; outY = p.ny; outZ = p.nz;
                }
                continue;
            }
            Body p = bodies[2 * i + j];
            // the real boxes first (their overlap and normal); apart, the grown ones say whether they can meet this
            // step (their normal is then the speculative contact's; inflation isn't linear along the edge axes, so
            // the real depth is never derived from the grown boxes)
            if (p.real == UNASKED) {
                p.real = separated(p, 0) ? APART : OVERLAP;
                if (p.real == OVERLAP) planes(p);
            }
            if (p.real == APART) {
                if (separated(p, margin)) continue;
                planes(p);
            }
            boolean real = p.real == OVERLAP;
            if (real && p.depth > depth) {
                depth = p.depth;
                outX = p.nx; outY = p.ny; outZ = p.nz;
            }
            if (!p.corners) corners(p);
            // each point's own gap to the other real box's face along n (n points from B to A)
            int before = count, src = real ? (2 * i + j) * PER_BODY : -1;
            double gx = halfB[j][0] + margin + 0.002, gy = halfB[j][1] + margin + 0.002, gz = halfB[j][2] + margin + 0.002;
            double[] at = cornerA[i], in = p.inB;
            for (int c = 0; c < 24; c += 3) {
                if (!(in[c] <= gx && in[c + 1] <= gy && in[c + 2] <= gz)) continue;
                double g = at[c] * p.nx + at[c + 1] * p.ny + at[c + 2] * p.nz - p.planeB;
                point(at[c], at[c + 1], at[c + 2], p.nx, p.ny, p.nz, g, real ? src + c / 3 : -1);
            }
            gx = halfA[i][0] + margin + 0.002; gy = halfA[i][1] + margin + 0.002; gz = halfA[i][2] + margin + 0.002;
            at = cornerB[j];
            in = p.inA;
            for (int c = 0; c < 24; c += 3) {
                if (!(in[c] <= gx && in[c + 1] <= gy && in[c + 2] <= gz)) continue;
                double g = p.planeA - (at[c] * p.nx + at[c + 1] * p.ny + at[c + 2] * p.nz);
                point(at[c], at[c + 1], at[c + 2], p.nx, p.ny, p.nz, g, real ? src + 8 + c / 3 : -1);
            }
            if (count == before) {                                 // edge across edge: the support planes' gap
                if (!real || !p.edge) {
                    double m = real ? 0 : margin;
                    Terrain.overlapPoint(boxA[i], ua, grown(halfA[i], m), boxB[j], ub, grown(halfB[j], m), hit);
                    p.edgeX = hit.px; p.edgeY = hit.py; p.edgeZ = hit.pz;
                    p.edge = real;
                }
                point(p.edgeX, p.edgeY, p.edgeZ, p.nx, p.ny, p.nz, real ? M.neg(p.depth) : Math.max(0, p.planeA - p.planeB), real ? src + 16 : -1);
            }
        }
        overlap = depth;
        if (count == 0) return false;
        if (depth <= 0) {                                          // apart yet: the nearest point's normal names the hit
            int k0 = 0;
            for (int k = 1; k < count; k++) if (gap[k] < gap[k0]) k0 = k;
            outX = nx[k0]; outY = ny[k0]; outZ = nz[k0];
        }

        double e = Math.min(sa.restitution, sb.restitution);
        double wx = 0, wy = 0, wz = 0;                             // the points' sum, from A's centre
        for (int k = 0; k < count; k++) {
            relative(k);
            double vn = ox * nx[k] + oy * ny[k] + oz * nz[k];
            // apart (gap > 0): it may close by its gap within the step and no more; touching: bounce or stop
            boolean meets = gap[k] <= 0 || M.neg(vn) * CarSim.DT >= gap[k];
            if (meets) closing = Math.max(closing, M.neg(vn));
            target[k] = gap[k] > 0 ? M.neg(gap[k]) / CarSim.DT : M.neg(vn) > BOUNCE_SPEED ? M.neg(e) * vn : 0;
            jn[k] = 0;
            jtx[k] = jty[k] = jtz[k] = 0;
            wx += rax[k]; wy += ray[k]; wz += raz[k];
        }
        double each = 1.0 / count;
        a.rockTimer = b.rockTimer = 0;                           // moved from outside its own step: not "rocking on the spot"
        if (velocities) sweeps();
        double dvx = vax - a.vx, dvy = vay - a.vy, dvz = vaz - a.vz;
        boolean pushed = dvx * dvx + dvy * dvy + dvz * dvz > 0;
        impulseX = dvx * sa.mass; impulseY = dvy * sa.mass; impulseZ = dvz * sa.mass;
        pointX = pax + wx * each; pointY = pay + wy * each; pointZ = paz + wz * each;
        if (pushed) {
            // each car's speed at the point before the hit
            Vec3 arm = new Vec3(wx, wy, wz).scale(each), out = new Vec3(outX, outY, outZ), p = new Vec3(pointX, pointY, pointZ);
            Vec3 hitVa = a.velocity().add(a.angularVelocity().cross(arm));
            Vec3 hitVb = b.velocity().add(b.angularVelocity().cross(arm.add(new Vec3(dx, dy, dz))));
            if (a.asleep) a.wake();
            if (b.asleep) b.wake();
            CarSim.against(sa, a, dvx, dvy, dvz);
            CarSim.against(sb, b, vbx - b.vx, vby - b.vy, vbz - b.vz);
            a.vx = vax; a.vy = vay; a.vz = vaz; a.wx = wax; a.wy = way; a.wz = waz;
            b.vx = vbx; b.vy = vby; b.vz = vbz; b.wx = wbx; b.wy = wby; b.wz = wbz;
            record(a, out, p, hitVa);
            record(b, out.scale(-1), p, hitVb);
        }
        if (depth > SLOP && fixPositions) {
            // positions only (no speed added), split by each car's resistance along the normal: a parked car standing
            // on its handbrake is held to the ground, so along the ground it counts 10× its mass (a steady push it
            // holds doesn't walk it along); straight up or down, mass alone
            double flat = outX * outX + outZ * outZ;
            double ia = pinA ? 0 : (1 / sa.mass) * (1 - flat * held(a)), ib = pinB ? 0 : (1 / sb.mass) * (1 - flat * held(b)), total = ia + ib;
            double fix = total > 0 ? FIX * (depth - SLOP) : 0;
            if (total == 0) total = 1;
            double ma = fix * ia / total, mb = M.neg(fix) * ib / total;
            a.px = pax + outX * ma; a.py = pay + outY * ma; a.pz = paz + outZ * ma;
            b.px = pbx + outX * mb; b.py = pby + outY * mb; b.pz = pbz + outZ * mb;
        }
        return pushed;
    }

    /** The sequential impulses over this solve's points: {@link #ROUNDS} sweeps, friction then normal at each point. */
    private void sweeps() {
        iax = sa.inertiaX; iay = sa.inertiaY; iaz = sa.inertiaZ;
        ibx = sb.inertiaX; iby = sb.inertiaY; ibz = sb.inertiaZ;
        invA = 1 / sa.mass;
        invB = 1 / sb.mass;
        double mu = (sa.contactFriction + sb.contactFriction) / 2;
        for (int k = 0; k < count; k++) {
            int s = source[k];
            double m = s < 0 ? 0 : massOf[s];
            if (m == 0) {
                m = inverseMass(k, nx[k], ny[k], nz[k]);
                if (s >= 0) massOf[s] = m;
            }
            along[k] = m;
        }
        for (int round = 0; round < ROUNDS; round++) {
            boolean still = true;
            for (int k = 0; k < count; k++) {
                double x = nx[k], y = ny[k], z = nz[k];
                // friction first (bounded by the normal impulse so far), then the normal
                if (jn[k] > 0) {
                    relative(k);
                    double off = M.neg(ox * x + oy * y + oz * z);
                    double sx = ox + x * off, sy = oy + y * off, sz = oz + z * off, sl = Math.sqrt(sx * sx + sy * sy + sz * sz);
                    if (sl > 1e-9) {
                        double over = 1 / sl, tx = sx * over, ty = sy * over, tz = sz * over;
                        double f = M.neg(sl) / inverseMass(k, tx, ty, tz);
                        double fx = jtx[k] + tx * f, fy = jty[k] + ty * f, fz = jtz[k] + tz * f;
                        double len = Math.sqrt(fx * fx + fy * fy + fz * fz), max = mu * jn[k];
                        if (len > max) {
                            double cut = max / len;
                            fx = fx * cut; fy = fy * cut; fz = fz * cut;
                        }
                        apply(k, fx - jtx[k], fy - jty[k], fz - jtz[k]);
                        jtx[k] = fx; jty[k] = fy; jtz[k] = fz;
                        still = false;
                    }
                }
                double old = jn[k];
                relative(k);
                double now = Math.max(0, old + (target[k] - (ox * x + oy * y + oz * z)) / along[k]), dj = now - old;
                jn[k] = now;
                // no impulse: adding its zeros changes no number but a zero (its sign), so with none about it is skipped
                if (dj == 0 && vax != 0 && vay != 0 && vaz != 0 && wax != 0 && way != 0 && waz != 0
                        && vbx != 0 && vby != 0 && vbz != 0 && wbx != 0 && wby != 0 && wbz != 0) continue;
                apply(k, x * dj, y * dj, z * dj);
                still = false;
            }
            if (still) return;                                     // nothing changed: the sweeps left would change nothing
        }
    }

    private final double[] along = new double[MAX_POINTS];

    /** 0.9 for a parked car standing still (empty, below 0.5 m/s, on the ground), fading out to 0 at 1 m/s; else 0. */
    private static double held(CarState s) {
        if (s.occupied || s.airborne) return 0;
        double v = s.speed();
        return 0.9 * Math.max(0, Math.min(1, 2 - 2 * v));
    }

    /** The hardest contact of the tick, as for a wall: damage and sounds read it from the state. */
    private void record(CarState s, Vec3 n, Vec3 p, Vec3 v) {
        if (closing <= s.impact) return;
        s.impact = closing;
        s.impactNx = n.x; s.impactNy = n.y; s.impactNz = n.z;
        s.impactPx = p.x; s.impactPy = p.y; s.impactPz = p.z;
        s.impactVx = v.x; s.impactVy = v.y; s.impactVz = v.z;
    }

    /** Takes in the two poses; what was kept for other ones is forgotten. */
    private void pose(CarState a, CarState b) {
        long ax = Double.doubleToRawLongBits(a.px), ay = Double.doubleToRawLongBits(a.py), az = Double.doubleToRawLongBits(a.pz);
        long aqw = Double.doubleToRawLongBits(a.qw), aqx = Double.doubleToRawLongBits(a.qx), aqy = Double.doubleToRawLongBits(a.qy), aqz = Double.doubleToRawLongBits(a.qz);
        long bx = Double.doubleToRawLongBits(b.px), by = Double.doubleToRawLongBits(b.py), bz = Double.doubleToRawLongBits(b.pz);
        long bqw = Double.doubleToRawLongBits(b.qw), bqx = Double.doubleToRawLongBits(b.qx), bqy = Double.doubleToRawLongBits(b.qy), bqz = Double.doubleToRawLongBits(b.qz);
        if (posed && ax == kax && ay == kay && az == kaz && aqw == kaqw && aqx == kaqx && aqy == kaqy && aqz == kaqz
                && bx == kbx && by == kby && bz == kbz && bqw == kbqw && bqx == kbqx && bqy == kbqy && bqz == kbqz) return;
        kax = ax; kay = ay; kaz = az; kaqw = aqw; kaqx = aqx; kaqy = aqy; kaqz = aqz;
        kbx = bx; kby = by; kbz = bz; kbqw = bqw; kbqx = bqx; kbqy = bqy; kbqz = bqz;
        posed = true;
        pax = a.px; pay = a.py; paz = a.pz; qaw = a.qw; qax = a.qx; qay = a.qy; qaz = a.qz;
        pbx = b.px; pby = b.py; pbz = b.pz; qbw = b.qw; qbx = b.qx; qby = b.qy; qbz = b.qz;
        dx = pax - pbx; dy = pay - pby; dz = paz - pbz;
        Quat qa = a.rotation(), qb = b.rotation();
        ua = new Vec3[]{qa.rotate(Vec3.LEFT), qa.rotate(Vec3.UP), qa.rotate(Vec3.FORWARD)};
        ub = new Vec3[]{qb.rotate(Vec3.LEFT), qb.rotate(Vec3.UP), qb.rotate(Vec3.FORWARD)};
        place(a.position(), qa, ua, centreA, halfA, boxA, cornerA);
        place(b.position(), qb, ub, centreB, halfB, boxB, cornerB);
        for (Body p : bodies) {
            p.axes = 0;
            p.apart = -1;
            p.real = UNASKED;
            p.corners = p.edge = false;
        }
        for (Tyre p : tyres) {
            p.axes = 0;
            p.gap = Double.NEGATIVE_INFINITY;
        }
        for (int k = 0; k < massOf.length; k++) massOf[k] = 0;
    }

    /** One car's box centres and the corners of its hull and cabin in the world. */
    private static void place(Vec3 at, Quat q, Vec3[] u, Vec3[] centre, double[][] half, Vec3[] box, double[][] corner) {
        for (int i = 0; i < centre.length; i++) {
            if (centre[i] == null) continue;
            box[i] = at.add(q.rotate(centre[i]));
            if (i >= 2) continue;
            for (int c = 0; c < 8; c++) {
                Vec3 w = box[i].addScaled(u[0], (c & 1) == 0 ? M.neg(half[i][0]) : half[i][0])
                        .addScaled(u[1], (c & 2) == 0 ? M.neg(half[i][1]) : half[i][1])
                        .addScaled(u[2], (c & 4) == 0 ? M.neg(half[i][2]) : half[i][2]);
                corner[i][3 * c] = w.x; corner[i][3 * c + 1] = w.y; corner[i][3 * c + 2] = w.z;
            }
        }
    }

    /**
     * Separating axes of a body pair, both boxes grown by {@code by} on every side; apart: true. Else the depth and
     * normal are in the pair. The same test as {@link Terrain#obbObb} number for number, its axes kept between calls.
     */
    private boolean separated(Body p, double by) {
        double[] ha = halfA[p.i], hb = halfB[p.j], t = p.axis;
        double a0 = ha[0], a1 = ha[1], a2 = ha[2], b0 = hb[0], b1 = hb[1], b2 = hb[2];
        if (by != 0) { a0 = a0 + by; a1 = a1 + by; a2 = a2 + by; b0 = b0 + by; b1 = b1 + by; b2 = b2 + by; }
        if (p.apart >= 0) {
            int o = p.apart * 11;
            if (a0 * t[o + 3] + a1 * t[o + 4] + a2 * t[o + 5] + (b0 * t[o + 6] + b1 * t[o + 7] + b2 * t[o + 8]) - Math.abs(t[o + 9]) <= 0) return true;
        }
        double bestScore = Double.POSITIVE_INFINITY, bestDepth = 0;
        int best = -1;
        for (int k = 0; k < 15; k++) {
            if (k == p.axes) axis(p, k);
            int o = k * 11;
            if (t[o + 10] == 0) continue;
            double depth = a0 * t[o + 3] + a1 * t[o + 4] + a2 * t[o + 5] + (b0 * t[o + 6] + b1 * t[o + 7] + b2 * t[o + 8]) - Math.abs(t[o + 9]);
            if (depth <= 0) {
                p.apart = k;
                return true;
            }
            double score = (k >= 6 ? depth * 1.05 : depth) * t[o + 10];
            if (score < bestScore) {
                bestScore = score;
                bestDepth = depth;
                best = o;
            }
        }
        double sign = t[best + 9] >= 0 ? 1 : -1;
        p.depth = bestDepth;
        p.nx = t[best] * sign; p.ny = t[best + 1] * sign; p.nz = t[best + 2] * sign;
        return false;
    }

    /** Works out separating axis k of a body pair: A's three, B's three, their nine cross products. */
    private void axis(Body p, int k) {
        double x, y, z;
        int o = k * 11;
        double[] t = p.axis;
        p.axes = k + 1;
        if (k < 6) {
            Vec3 u = k < 3 ? ua[k] : ub[k - 3];
            x = u.x; y = u.y; z = u.z;
        } else {
            Vec3 u = ua[(k - 6) / 3], v = ub[(k - 6) % 3];
            x = u.y * v.z - u.z * v.y; y = u.z * v.x - u.x * v.z; z = u.x * v.y - u.y * v.x;
            double l = Math.sqrt(x * x + y * y + z * z);
            if (l < 1e-6) {
                t[o + 10] = 0;
                return;
            }
            l = 1 / l;
            x = x * l; y = y * l; z = z * l;
        }
        t[o] = x; t[o + 1] = y; t[o + 2] = z;
        for (int m = 0; m < 3; m++) {
            Vec3 u = ua[m], v = ub[m];
            t[o + 3 + m] = Math.abs(x * u.x + y * u.y + z * u.z);
            t[o + 6 + m] = Math.abs(x * v.x + y * v.y + z * v.z);
        }
        Vec3 ca = boxA[p.i], cb = boxB[p.j];
        t[o + 9] = x * (ca.x - cb.x) + y * (ca.y - cb.y) + z * (ca.z - cb.z);
        // cars mostly meet side on: up or down only where that overlap is clearly the shallow one (Terrain.obbObb)
        t[o + 10] = Math.abs(y) > 0.7 ? 3 : 1;
    }

    /** A's face toward B and B's face toward A along the pair's normal (the real boxes'). */
    private void planes(Body p) {
        Vec3 n = new Vec3(p.nx, p.ny, p.nz);
        p.planeA = boxA[p.i].dot(n) - extent(ua, halfA[p.i], n);
        p.planeB = boxB[p.j].dot(n) + extent(ub, halfB[p.j], n);
    }

    private void corners(Body p) {
        p.corners = true;
        inside(cornerA[p.i], boxB[p.j], ub, p.inB);
        inside(cornerB[p.j], boxA[p.i], ua, p.inA);
    }

    private static void inside(double[] corner, Vec3 c, Vec3[] u, double[] out) {
        for (int k = 0; k < 24; k += 3) {
            double x = corner[k] - c.x, y = corner[k + 1] - c.y, z = corner[k + 2] - c.z;
            for (int m = 0; m < 3; m++) out[k + m] = Math.abs(x * u[m].x + y * u[m].y + z * u[m].z);
        }
    }

    private static double[] grown(double[] h, double by) {
        return by == 0 ? h : new double[]{h[0] + by, h[1] + by, h[2] + by};
    }

    /** How far a box reaches along a direction from its centre. */
    private static double extent(Vec3[] u, double[] h, Vec3 n) {
        return h[0] * Math.abs(u[0].dot(n)) + h[1] * Math.abs(u[1].dot(n)) + h[2] * Math.abs(u[2].dot(n));
    }

    private static double extent(Vec3[] u, double[] h, double x, double y, double z) {
        return h[0] * Math.abs(u[0].x * x + u[0].y * y + u[0].z * z) + h[1] * Math.abs(u[1].x * x + u[1].y * y + u[1].z * z)
                + h[2] * Math.abs(u[2].x * x + u[2].y * y + u[2].z * z);
    }

    private void point(double x, double y, double z, double normalX, double normalY, double normalZ, double g, int src) {
        if (count == MAX_POINTS) return;
        gap[count] = g;
        nx[count] = normalX; ny[count] = normalY; nz[count] = normalZ;
        rax[count] = x - pax; ray[count] = y - pay; raz[count] = z - paz;
        rbx[count] = x - pbx; rby[count] = y - pby; rbz[count] = z - pbz;
        source[count++] = src;
    }

    /**
     * Tyre (axle along its car's x, radius = its half height) against box O: do they meet within the margin? Then its
     * gap, normal (from B to A) and point are in the pair. Works out only as many separating axes as it takes to tell.
     */
    private boolean meets(Tyre p) {
        if (p.axes < 8) {
            if (p.gap >= margin) return false;
            boolean tyreOnA = p.i >= 2;
            Vec3 c = tyreOnA ? boxA[p.i] : boxB[p.j], co = tyreOnA ? boxB[p.j] : boxA[p.i];
            Vec3[] u = tyreOnA ? ua : ub, uo = tyreOnA ? ub : ua;
            double[] h = tyreOnA ? halfA[p.i] : halfB[p.j], ho = tyreOnA ? halfB[p.j] : halfA[p.i];
            double r = h[1], ux = u[0].x, uy = u[0].y, uz = u[0].z;
            double ccx = c.x - co.x, ccy = c.y - co.y, ccz = c.z - co.z;
            // the gap to a real cylinder (flat sides at the tyre's width, not a capsule bulging a radius past them), by
            // separating axes: the box's three faces (the cylinder's reach along each), the axle (the box's reach over the
            // tyre's width), each box edge across the axle (a corner on a side) and the radial line to the box's point
            // nearest the axle (a face or edge on the tread). The largest separation is the gap (> 0 apart, < 0 the
            // shallowest way out), so it never jumps as the box crosses a side; n points from the box to the tyre
            while (p.axes < 8) {
                int k = p.axes++;
                double x, y, z, reach;
                if (k < 4) {
                    Vec3 m = k < 3 ? uo[k] : u[0];
                    x = m.x; y = m.y; z = m.z;
                    if (k < 3) {
                        double cosA = Math.abs(x * ux + y * uy + z * uz);
                        reach = ho[k] + cosA * h[0] + r * Math.sqrt(Math.max(0, 1 - cosA * cosA));
                    } else reach = h[0] + extent(uo, ho, x, y, z);
                } else {
                    if (k < 7) {
                        Vec3 v = uo[k - 4];
                        x = v.y * uz - v.z * uy; y = v.z * ux - v.x * uz; z = v.x * uy - v.y * ux;
                    } else {
                        // the box's point nearest the axle segment: two alternations settle it for any pose a car meets
                        Vec3 axle = c, onBox = co;
                        for (int it = 0; it < 3; it++) {
                            onBox = clampInto(axle, co, uo, ho);
                            double t = Math.max(M.neg(h[0]), Math.min(h[0], onBox.sub(c).dot(u[0])));
                            axle = c.addScaled(u[0], t);
                        }
                        p.atX = onBox.x; p.atY = onBox.y; p.atZ = onBox.z;
                        // a tyre's upper half sits in its arch, inside its own hull (which reaches down to the hubs): a
                        // box point in there has come through the hull, which carries that contact; a tyre standing
                        // proud of the body, or anything under the hubs, still meets the tyre
                        // (a one-box body has no separate hull)
                        Vec3 hull = tyreOnA ? boxA[0] : boxB[0], in = hull == null ? null : onBox.sub(hull);
                        double[] hh = tyreOnA ? halfA[0] : halfB[0];
                        p.inHull = in != null && Math.abs(in.dot(u[0])) <= hh[0] && Math.abs(in.dot(u[1])) <= hh[1] && Math.abs(in.dot(u[2])) <= hh[2];
                        Vec3 rel = onBox.sub(c), m = rel.addScaled(u[0], M.neg(rel.dot(u[0])));
                        x = m.x; y = m.y; z = m.z;
                    }
                    double ml = Math.sqrt(x * x + y * y + z * z);
                    if (ml < 1e-6) continue;
                    ml = 1 / ml;
                    x = x * ml; y = y * ml; z = z * ml;
                    reach = r + extent(uo, ho, x, y, z);
                }
                double dm = ccx * x + ccy * y + ccz * z, sep = Math.abs(dm) - reach;
                if (sep > p.gap) {
                    p.gap = sep;
                    double sign = dm >= 0 ? 1 : -1;
                    p.nx = x * sign; p.ny = y * sign; p.nz = z * sign;
                    if (!tyreOnA) { p.nx = p.nx * -1; p.ny = p.ny * -1; p.nz = p.nz * -1; }
                    if (sep >= margin) return false;               // apart by more than they can close, whatever the rest say
                }
            }
        }
        return p.gap < margin && !p.inHull;
    }

    private static Vec3 clampInto(Vec3 x, Vec3 c, Vec3[] u, double[] h) {
        Vec3 l = x.sub(c), p = c;
        for (int k = 0; k < 3; k++) p = p.addScaled(u[k], Math.max(M.neg(h[k]), Math.min(h[k], l.dot(u[k]))));
        return p;
    }

    /** A's velocity relative to B at contact k, into ox, oy, oz. */
    private void relative(int k) {
        double ax = rax[k], ay = ray[k], az = raz[k], bx = rbx[k], by = rby[k], bz = rbz[k];
        ox = vax + (way * az - waz * ay) - vbx - (wby * bz - wbz * by);
        oy = vay + (waz * ax - wax * az) - vby - (wbz * bx - wbx * bz);
        oz = vaz + (wax * ay - way * ax) - vbz - (wbx * by - wby * bx);
    }

    /** Rotates (x, y, z) into the car's frame, divides by its inertia, rotates it back: I⁻¹ · v in the world, into ox, oy, oz. */
    private void overInertia(double qw, double qx, double qy, double qz, double ix, double iy, double iz, double x, double y, double z) {
        double cx = M.neg(qx), cy = M.neg(qy), cz = M.neg(qz);
        double tx = 2 * (cy * z - cz * y), ty = 2 * (cz * x - cx * z), tz = 2 * (cx * y - cy * x);
        double lx = (x + qw * tx + (cy * tz - cz * ty)) / ix, ly = (y + qw * ty + (cz * tx - cx * tz)) / iy, lz = (z + qw * tz + (cx * ty - cy * tx)) / iz;
        tx = 2 * (qy * lz - qz * ly); ty = 2 * (qz * lx - qx * lz); tz = 2 * (qx * ly - qy * lx);
        ox = lx + qw * tx + (qy * tz - qz * ty);
        oy = ly + qw * ty + (qz * tx - qx * tz);
        oz = lz + qw * tz + (qx * ty - qy * tx);
    }

    private double inverseMass(int k, double x, double y, double z) {
        double rx = rax[k], ry = ray[k], rz = raz[k];
        overInertia(qaw, qax, qay, qaz, iax, iay, iaz, ry * z - rz * y, rz * x - rx * z, rx * y - ry * x);
        double onA = x * (oy * rz - oz * ry) + y * (oz * rx - ox * rz) + z * (ox * ry - oy * rx);
        rx = rbx[k]; ry = rby[k]; rz = rbz[k];
        overInertia(qbw, qbx, qby, qbz, ibx, iby, ibz, ry * z - rz * y, rz * x - rx * z, rx * y - ry * x);
        double onB = x * (oy * rz - oz * ry) + y * (oz * rx - ox * rz) + z * (ox * ry - oy * rx);
        return invA + invB + onA + onB;
    }

    /** The impulse (x, y, z) at contact k: on A, and its opposite on B. */
    private void apply(int k, double x, double y, double z) {
        double less = -1 / sb.mass;
        vax = vax + x * invA; vay = vay + y * invA; vaz = vaz + z * invA;
        vbx = vbx + x * less; vby = vby + y * less; vbz = vbz + z * less;
        double rx = rax[k], ry = ray[k], rz = raz[k];
        overInertia(qaw, qax, qay, qaz, iax, iay, iaz, ry * z - rz * y, rz * x - rx * z, rx * y - ry * x);
        wax = wax + ox; way = way + oy; waz = waz + oz;
        rx = rbx[k]; ry = rby[k]; rz = rbz[k];
        overInertia(qbw, qbx, qby, qbz, ibx, iby, ibz, ry * z - rz * y, rz * x - rx * z, rx * y - ry * x);
        wbx = wbx - ox; wby = wby - oy; wbz = wbz - oz;
    }
}
