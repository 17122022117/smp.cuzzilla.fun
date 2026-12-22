package fun.cuzzilla.smp.cars.physics;

/**
 * Car against car: one contact solve for two cars that touch, for a crash and for one car steadily shoving another.
 * Call it once per substep after both cars have stepped ({@link #tick} does that for a whole tick), with the pair always
 * in the same order (the lower car id first): client and server then get the same bits.
 *
 * <p>Each car is two oriented boxes, its hull and its cabin (unions of the spec's body boxes). Every corner of one box
 * inside the other is a contact point; the points are solved together (sequential impulses, accumulated and clamped, with
 * friction), so a bumper pressed flat against another carries a steady force instead of a row of hits. Slow contacts
 * don't bounce. The overlap left over is taken out a fifth per step, positions only, so it never adds speed. No
 * tunnelling: at 30 m/s closing two cars move 0.25 blocks per step, far less than a car is long.
 *
 * <p>Same rules as {@link CarSim}: + − × ÷ and sqrt only, a fixed order, no allocation-dependent state. One instance per
 * pair of specs and thread; nothing is kept between calls.
 */
public final class CarPair {
    private static final double SLOP = 0.01, BOUNCE_SPEED = 1.5;
    private static final int ROUNDS = 10, MAX_POINTS = 64;

    private final CarSpec sa, sb;
    private final Vec3[] centreA = new Vec3[2], centreB = new Vec3[2];
    private final double[][] halfA = new double[2][], halfB = new double[2][];
    private final double radiusA, radiusB;
    private final Terrain.Contact hit = new Terrain.Contact();

    private int count;
    private final Vec3[] normal = new Vec3[MAX_POINTS], ra = new Vec3[MAX_POINTS], rb = new Vec3[MAX_POINTS];
    private final double[] target = new double[MAX_POINTS], jn = new double[MAX_POINTS];
    private final Vec3[] jt = new Vec3[MAX_POINTS];
    private Vec3 va, wa, vb, wb;
    private Quat qa, qb;

    /** Results of the last {@link #solve}: closing speed at the contact before it (m/s), the impulse on A (N·s, world). */
    public double closing, impulseX, impulseY, impulseZ;
    /** How deep the two overlapped (blocks), 0 = apart. */
    public double overlap;
    /** Contact point (world). */
    public double pointX, pointY, pointZ;

    public CarPair(CarSpec a, CarSpec b) {
        sa = a;
        sb = b;
        radiusA = boxes(a, centreA, halfA);
        radiusB = boxes(b, centreB, halfB);
    }

    /** The hull (every body box below the roof) and the cabin (the boxes that reach it); returns the bounding radius. */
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
            // the wheels are solid too: the hull reaches down to the axles (nothing low slides under a truck)
            if (g == 0) for (CarSpec.Wheel w : s.wheels)
                y0 = Math.min(y0, w.y - w.restLength + s.mass * s.gravity / s.wheels.length / w.spring);
            if (x0 > x1) continue;                               // a one-box body has no separate hull
            centre[g] = new Vec3((x0 + x1) / 2, (y0 + y1) / 2, (z0 + z1) / 2);
            half[g] = new double[]{(x1 - x0) / 2, (y1 - y0) / 2, (z1 - z0) / 2};
            radius = Math.max(radius, centre[g].length() + new Vec3(half[g][0], half[g][1], half[g][2]).length());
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
        double depth = 0;
        Vec3 out = Vec3.UP;
        for (int i = 0; i < 2; i++) for (int j = 0; j < 2; j++) {
            if (centreA[i] == null || centreB[j] == null) continue;
            Vec3 ca = pa.add(qa.rotate(centreA[i])), cb = pb.add(qb.rotate(centreB[j]));
            if (!Terrain.obbObb(ca, ua, halfA[i], cb, ub, halfB[j], hit)) continue;
            Vec3 n = new Vec3(hit.nx, hit.ny, hit.nz);
            if (hit.depth > depth) {
                depth = hit.depth;
                out = n;
            }
            int before = count;
            corners(ca, ua, halfA[i], cb, ub, halfB[j], n, pa, pb);
            corners(cb, ub, halfB[j], ca, ua, halfA[i], n, pa, pb);
            if (count == before) point(new Vec3(hit.px, hit.py, hit.pz), n, pa, pb);   // edge across edge
        }
        overlap = depth;
        if (count == 0) return false;

        va = a.velocity(); wa = a.angularVelocity(); vb = b.velocity(); wb = b.angularVelocity();
        double e = Math.min(sa.restitution, sb.restitution), mu = (sa.contactFriction + sb.contactFriction) / 2;
        Vec3 where = Vec3.ZERO, before = va;
        for (int k = 0; k < count; k++) {
            double vn = relative(k).dot(normal[k]);
            closing = Math.max(closing, -vn);
            target[k] = -vn > BOUNCE_SPEED ? -e * vn : 0;
            jn[k] = 0;
            jt[k] = Vec3.ZERO;
            where = where.add(ra[k]);
        }
        Vec3 hitVa = va.add(wa.cross(where.scale(1.0 / count))), hitVb = vb.add(wb.cross(where.scale(1.0 / count).add(d)));
        for (int round = 0; round < ROUNDS; round++) for (int k = 0; k < count; k++) {
            Vec3 n = normal[k];
            // friction first (bounded by the normal impulse so far), then the normal
            Vec3 v = relative(k), slide = v.addScaled(n, -v.dot(n));
            double sl = slide.length();
            if (sl > 1e-9 && jn[k] > 0) {
                Vec3 t = slide.scale(1 / sl);
                Vec3 want = jt[k].addScaled(t, -sl / inverseMass(k, t));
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
        if (depth > SLOP) {
            // positions only (no speed added), split by each car's resistance along the normal: a parked car standing
            // on its handbrake is held to the ground, so along the ground it counts 10× its mass (a steady push it
            // holds doesn't walk it along); straight up or down, mass alone
            double flat = out.x * out.x + out.z * out.z;
            double ia = (1 / sa.mass) * (1 - flat * held(a)), ib = (1 / sb.mass) * (1 - flat * held(b)), total = ia + ib;
            double fix = 0.2 * (depth - SLOP);
            a.setPosition(pa.addScaled(out, fix * ia / total));
            b.setPosition(pb.addScaled(out, -fix * ib / total));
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

    /** Box P's corners inside box O (a hair outside counts: a face pressed on a face keeps all its corners). */
    private void corners(Vec3 cp, Vec3[] up, double[] hp, Vec3 co, Vec3[] uo, double[] ho, Vec3 n, Vec3 pa, Vec3 pb) {
        for (int c = 0; c < 8; c++) {
            Vec3 w = cp.addScaled(up[0], (c & 1) == 0 ? -hp[0] : hp[0]).addScaled(up[1], (c & 2) == 0 ? -hp[1] : hp[1])
                    .addScaled(up[2], (c & 4) == 0 ? -hp[2] : hp[2]);
            Vec3 l = w.sub(co);
            if (Math.abs(l.dot(uo[0])) <= ho[0] + 0.002 && Math.abs(l.dot(uo[1])) <= ho[1] + 0.002
                    && Math.abs(l.dot(uo[2])) <= ho[2] + 0.002) point(w, n, pa, pb);
        }
    }

    private void point(Vec3 w, Vec3 n, Vec3 pa, Vec3 pb) {
        if (count == MAX_POINTS) return;
        normal[count] = n;
        ra[count] = w.sub(pa);
        rb[count++] = w.sub(pb);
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
