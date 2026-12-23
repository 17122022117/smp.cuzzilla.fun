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
 * pair of specs and thread; nothing is kept between calls.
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

    private int count;
    private final Vec3[] normal = new Vec3[MAX_POINTS], ra = new Vec3[MAX_POINTS], rb = new Vec3[MAX_POINTS];
    private final double[] target = new double[MAX_POINTS], jn = new double[MAX_POINTS], gap = new double[MAX_POINTS];
    private double margin, planeA, planeB;
    private final Vec3[] jt = new Vec3[MAX_POINTS];
    private Vec3 va, wa, vb, wb;
    private Quat qa, qb;
    private Vec3 tyrePa, tyrePb;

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
        Vec3 pa = a.position(), pb = b.position(), d = pa.sub(pb);
        if (d.dot(d) > (radiusA + radiusB) * (radiusA + radiusB)) return false;
        qa = a.rotation();
        qb = b.rotation();
        Vec3[] ua = {qa.rotate(Vec3.LEFT), qa.rotate(Vec3.UP), qa.rotate(Vec3.FORWARD)};
        Vec3[] ub = {qb.rotate(Vec3.LEFT), qb.rotate(Vec3.UP), qb.rotate(Vec3.FORWARD)};
        count = 0;
        tyrePa = pa;
        tyrePb = pb;
        // swept: how far the two can close within the next substep (relative speed of the centres plus what spinning
        // adds at the hull's reach). Detection looks that far ahead; a point still apart is a speculative contact
        // that may close at most its gap per step, so no speed tunnels or sinks in, with nothing kept between calls
        va = a.velocity(); wa = a.angularVelocity(); vb = b.velocity(); wb = b.angularVelocity();
        margin = (va.sub(vb).length() + wa.length() * radiusA + wb.length() * radiusB) * CarSim.DT + 0.01;
        double depth = 0;
        Vec3 out = Vec3.UP;
        for (int i = 0; i < centreA.length; i++) for (int j = 0; j < centreB.length; j++) {
            if (centreA[i] == null || centreB[j] == null) continue;
            Vec3 ca = pa.add(qa.rotate(centreA[i])), cb = pb.add(qb.rotate(centreB[j]));
            if (i >= 2 || j >= 2) {
                // a tyre is a cylinder across its car (flat sides): it meets the other box at the box's point nearest its
                // axle, pushed out through the nearer of tread and side; only where the tyre stands proud of its body or
                // something is under the hubs (a box inside the body's sides at hub height came through the hull)
                boolean onA = i >= 2;
                int was = count;
                double dd = onA ? tyre(ca, ua, halfA[i], cb, ub, halfB[j], true) : tyre(cb, ub, halfB[j], ca, ua, halfA[i], false);
                if (count > was && dd > depth) {
                    depth = dd;
                    out = normal[count - 1];
                }
                continue;
            }
            double[] ia = grow(halfA[i]), ib = grow(halfB[j]);
            // the real boxes first (their overlap and normal); apart, the grown ones say whether they can meet this
            // step (their normal is then the speculative contact's; inflation isn't linear along the edge axes, so
            // the real depth is never derived from the grown boxes)
            double real;
            if (Terrain.obbObb(ca, ua, halfA[i], cb, ub, halfB[j], hit)) real = hit.depth;
            else if (Terrain.obbObb(ca, ua, ia, cb, ub, ib, hit)) real = -1e-9;
            else continue;
            Vec3 n = new Vec3(hit.nx, hit.ny, hit.nz);
            if (real > depth) {
                depth = real;
                out = n;
            }
            // each point's own gap to the other real box's face along n (n points from B to A)
            planeA = ca.dot(n) - extent(ua, halfA[i], n);          // A's face toward B
            planeB = cb.dot(n) + extent(ub, halfB[j], n);          // B's face toward A
            int before = count;
            cornersOf(ca, ua, halfA[i], cb, ub, ib, n, pa, pb, true);
            cornersOf(cb, ub, halfB[j], ca, ua, ia, n, pa, pb, false);
            if (count == before)                                   // edge across edge: the support planes' gap
                point(new Vec3(hit.px, hit.py, hit.pz), n, pa, pb, real > 0 ? M.neg(real) : Math.max(0, planeA - planeB));
        }
        overlap = depth;
        if (count == 0) return false;
        if (depth <= 0) {                                          // apart yet: the nearest point's normal names the hit
            int k0 = 0;
            for (int k = 1; k < count; k++) if (gap[k] < gap[k0]) k0 = k;
            out = normal[k0];
        }

        double e = Math.min(sa.restitution, sb.restitution), mu = (sa.contactFriction + sb.contactFriction) / 2;
        Vec3 where = Vec3.ZERO, before = va;
        for (int k = 0; k < count; k++) {
            double vn = relative(k).dot(normal[k]);
            // apart (gap > 0): it may close by its gap within the step and no more; touching: bounce or stop
            boolean meets = gap[k] <= 0 || M.neg(vn) * CarSim.DT >= gap[k];
            if (meets) closing = Math.max(closing, M.neg(vn));
            target[k] = gap[k] > 0 ? M.neg(gap[k]) / CarSim.DT : M.neg(vn) > BOUNCE_SPEED ? M.neg(e) * vn : 0;
            jn[k] = 0;
            jt[k] = Vec3.ZERO;
            where = where.add(ra[k]);
        }
        Vec3 hitVa = va.add(wa.cross(where.scale(1.0 / count))), hitVb = vb.add(wb.cross(where.scale(1.0 / count).add(d)));
        for (int round = 0; round < (velocities ? ROUNDS : 0); round++) for (int k = 0; k < count; k++) {
            Vec3 n = normal[k];
            // friction first (bounded by the normal impulse so far), then the normal
            Vec3 v = relative(k), slide = v.addScaled(n, M.neg(v.dot(n)));
            double sl = slide.length();
            if (sl > 1e-9 && jn[k] > 0) {
                Vec3 t = slide.scale(1 / sl);
                Vec3 want = jt[k].addScaled(t, M.neg(sl) / inverseMass(k, t));
                double len = want.length(), max = mu * jn[k];
                if (len > max) want = want.scale(max / len);
                apply(k, want.sub(jt[k]));
                jt[k] = want;
            }
            double old = jn[k];
            jn[k] = Math.max(0, old + (target[k] - relative(k).dot(n)) / inverseMass(k, n));
            apply(k, n.scale(jn[k] - old));
        }
        Vec3 dv = va.sub(before);
        boolean pushed = dv.dot(dv) > 0;
        impulseX = dv.x * sa.mass; impulseY = dv.y * sa.mass; impulseZ = dv.z * sa.mass;
        Vec3 p = pa.add(where.scale(1.0 / count));
        pointX = p.x; pointY = p.y; pointZ = p.z;
        if (pushed) {
            if (a.asleep) a.wake();
            if (b.asleep) b.wake();
            a.setVelocity(va);
            a.setAngularVelocity(wa);
            b.setVelocity(vb);
            b.setAngularVelocity(wb);
            record(a, out, p, hitVa);
            record(b, out.scale(-1), p, hitVb);
        }
        if (depth > SLOP && fixPositions) {
            // positions only (no speed added), split by each car's resistance along the normal: a parked car standing
            // on its handbrake is held to the ground, so along the ground it counts 10× its mass (a steady push it
            // holds doesn't walk it along); straight up or down, mass alone
            double flat = out.x * out.x + out.z * out.z;
            double ia = pinA ? 0 : (1 / sa.mass) * (1 - flat * held(a)), ib = pinB ? 0 : (1 / sb.mass) * (1 - flat * held(b)), total = ia + ib;
            double fix = total > 0 ? FIX * (depth - SLOP) : 0;
            if (total == 0) total = 1;
            a.setPosition(pa.addScaled(out, fix * ia / total));
            b.setPosition(pb.addScaled(out, M.neg(fix) * ib / total));
        }
        return pushed;
    }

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

    /**
     * Box P's real corners inside box O grown by the margin (a hair outside counts: a face pressed on a face keeps all
     * its corners), each with its gap to the other car's real face along n.
     */
    private void cornersOf(Vec3 cp, Vec3[] up, double[] hp, Vec3 co, Vec3[] uo, double[] ho, Vec3 n, Vec3 pa, Vec3 pb,
                           boolean pIsA) {
        for (int c = 0; c < 8; c++) {
            Vec3 w = cp.addScaled(up[0], (c & 1) == 0 ? M.neg(hp[0]) : hp[0]).addScaled(up[1], (c & 2) == 0 ? M.neg(hp[1]) : hp[1])
                    .addScaled(up[2], (c & 4) == 0 ? M.neg(hp[2]) : hp[2]);
            Vec3 l = w.sub(co);
            if (Math.abs(l.dot(uo[0])) <= ho[0] + 0.002 && Math.abs(l.dot(uo[1])) <= ho[1] + 0.002
                    && Math.abs(l.dot(uo[2])) <= ho[2] + 0.002)
                point(w, n, pa, pb, pIsA ? w.dot(n) - planeB : planeA - w.dot(n));
        }
    }

    private double[] grow(double[] h) { return new double[]{h[0] + margin, h[1] + margin, h[2] + margin}; }

    /** How far a box reaches along a direction from its centre. */
    private static double extent(Vec3[] u, double[] h, Vec3 n) {
        return h[0] * Math.abs(u[0].dot(n)) + h[1] * Math.abs(u[1].dot(n)) + h[2] * Math.abs(u[2].dot(n));
    }

    private void point(Vec3 w, Vec3 n, Vec3 pa, Vec3 pb, double g) {
        if (count == MAX_POINTS) return;
        gap[count] = g;
        normal[count] = n;
        ra[count] = w.sub(pa);
        rb[count++] = w.sub(pb);
    }

    /**
     * Tyre (axle along its car's x, radius = its half height) against box O: adds the contact point and returns its
     * depth, 0 if apart. tyreOnA says which car the tyre belongs to (the normal always points from B to A).
     */
    private double tyre(Vec3 c, Vec3[] u, double[] h, Vec3 co, Vec3[] uo, double[] ho, boolean tyreOnA) {
        if (count == MAX_POINTS) return 0;
        double r = h[1];
        // the box's point nearest the axle segment: two alternations settle it for any pose a car meets
        Vec3 axle = c, onBox = co;
        for (int it = 0; it < 3; it++) {
            onBox = clampInto(axle, co, uo, ho);
            double t = Math.max(M.neg(h[0]), Math.min(h[0], onBox.sub(c).dot(u[0])));
            axle = c.addScaled(u[0], t);
        }
        // the gap to a real cylinder (flat sides at the tyre's width, not a capsule bulging a radius past them), by
        // separating axes: the box's three faces (the cylinder's reach along each), the axle (the box's reach over the
        // tyre's width), each box edge across the axle (a corner on a side) and the radial line to the box's point
        // nearest the axle (a face or edge on the tread). The largest separation is the gap (> 0 apart, < 0 the
        // shallowest way out), so it never jumps as the box crosses a side; n points from the box to the tyre
        Vec3 cc = c.sub(co);
        double gap = Double.NEGATIVE_INFINITY;
        Vec3 n = Vec3.UP;
        for (int k = 0; k < 8; k++) {
            Vec3 m;
            double reach;
            if (k < 3) {
                m = uo[k];
                double cosA = Math.abs(m.dot(u[0]));
                reach = ho[k] + cosA * h[0] + r * Math.sqrt(Math.max(0, 1 - cosA * cosA));
            } else if (k == 3) {
                m = u[0];
                reach = h[0] + extent(uo, ho, m);
            } else {
                if (k < 7) m = uo[k - 4].cross(u[0]);
                else {
                    Vec3 rel = onBox.sub(c);
                    m = rel.addScaled(u[0], M.neg(rel.dot(u[0])));
                }
                double ml = m.length();
                if (ml < 1e-6) continue;
                m = m.scale(1 / ml);
                reach = r + extent(uo, ho, m);
            }
            double dm = cc.dot(m), sep = Math.abs(dm) - reach;
            if (sep > gap) {
                gap = sep;
                n = m.scale(dm >= 0 ? 1 : -1);
            }
        }
        if (gap >= margin) return -1;
        // a tyre's upper half sits in its arch, inside its own hull (which reaches down to the hubs): a box point in
        // there has come through the hull, which carries that contact; a tyre standing proud of the body, or anything
        // under the hubs, still meets the tyre
        Vec3 hc = tyreOnA ? tyrePa.add(qa.rotate(centreA[0])) : tyrePb.add(qb.rotate(centreB[0]));
        double[] hh = tyreOnA ? halfA[0] : halfB[0];
        Vec3 inHull = onBox.sub(hc);
        if (Math.abs(inHull.dot(u[0])) <= hh[0] && Math.abs(inHull.dot(u[1])) <= hh[1] && Math.abs(inHull.dot(u[2])) <= hh[2]) return -1;
        if (!tyreOnA) n = n.scale(-1);
        point(onBox, n, tyrePa, tyrePb, gap);
        return M.neg(gap);
    }

    private static Vec3 clampInto(Vec3 x, Vec3 c, Vec3[] u, double[] h) {
        Vec3 l = x.sub(c), p = c;
        for (int k = 0; k < 3; k++) p = p.addScaled(u[k], Math.max(M.neg(h[k]), Math.min(h[k], l.dot(u[k]))));
        return p;
    }

    /** A's velocity relative to B at contact k. */
    private Vec3 relative(int k) { return va.add(wa.cross(ra[k])).sub(vb).sub(wb.cross(rb[k])); }

    private double inverseMass(int k, Vec3 dir) {
        Vec3 ia = qa.rotate(qa.unrotate(ra[k].cross(dir)).div(sa.inertia()));
        Vec3 ib = qb.rotate(qb.unrotate(rb[k].cross(dir)).div(sb.inertia()));
        return 1 / sa.mass + 1 / sb.mass + dir.dot(ia.cross(ra[k])) + dir.dot(ib.cross(rb[k]));
    }

    private void apply(int k, Vec3 j) {
        va = va.addScaled(j, 1 / sa.mass);
        vb = vb.addScaled(j, -1 / sb.mass);
        wa = wa.add(qa.rotate(qa.unrotate(ra[k].cross(j)).div(sa.inertia())));
        wb = wb.sub(qb.rotate(qb.unrotate(rb[k].cross(j)).div(sb.inertia())));
    }
}
